package io.github.oinzc.flamecontractor.core.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Network
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.oinzc.flamecontractor.core.diagnostics.DiagnosticLogStore
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

interface ApkInstallLauncherHost {
    fun launchApkInstallerForResult(intent: Intent)
}

/**
 * Android 应用内自动检查更新核心引擎：
 * - 单例由 `AppContainer` 持有，复用 OkHttp 负责拉取 `latest.json` 与流式下载 APK；
 * - 支持自动检查（6 小时节流、静默失败、尊重忽略版本）与手动检查（绕过节流与忽略）；
 * - 生产环境强制要求 `https://` 清单与下载链接（禁止 HTTPS->HTTP 降级重定向）；
 * - 下载过程受 150 MB 体积上限保护，完成后流式计算 SHA-256 校验，通过后原子落盘并清理旧包；
 * - 支持 `canRequestPackageInstalls()` 授权引导与返回 App 自动续接拉起系统安装器。
 */
class AppUpdateManager(
    private val preferencesStore: AppUpdatePreferencesStore,
    private val manifestUrlProvider: () -> String,
    private val currentVersionName: String,
    private val currentVersionCode: Long,
    private val isDebugVariant: Boolean,
    private val cacheDir: File,
    okHttpClient: OkHttpClient = defaultHttpClient(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val allowCleartextForTests: Boolean = false,
    private val minAutoCheckIntervalMs: Long = AppUpdatePreferencesStore.DEFAULT_AUTO_CHECK_INTERVAL_MS,
    private val maxApkBytes: Long = MAX_APK_BYTES,
    private val canRequestPackageInstalls: (Context) -> Boolean = ::defaultCanRequestPackageInstalls,
    private val installerLauncher: (Context, File) -> Unit = ::defaultLaunchApkInstaller,
    private val diagnosticLog: (category: String, event: String, level: String, detail: String) -> Unit =
        { category, event, level, detail ->
            DiagnosticLogStore.recordGlobal(
                category = category,
                event = event,
                level = level,
                detail = detail,
            )
        },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val retryJitterRatio: () -> Double = { Random.nextDouble(-0.2, 0.2) },
    private val onReleaseDiscovered: (AppUpdateRelease, Boolean, AppUpdateTrigger) -> Unit = { _, _, _ -> },
    private val cancelAppUpdateNotifications: () -> Unit = {},
    private val nextScheduledWakeAtEpochMs: () -> Long? = { null },
    private val onInstallHandoffCancelled: () -> Unit = {},
    private val onInstallConfirmationPendingInBackground: (String?) -> Unit = {},
    private val isInstallSessionAlive: (Int) -> Boolean = { true },
    private val abandonInstallSession: (Int) -> Unit = {},
    private val hasPreviousInstall: () -> Boolean = { false },
    private val onPreDownloadStateChanged: (AppUpdateUiState) -> Unit = {},
    private val onPreDownloadReady: (AppUpdateRelease, Boolean) -> Unit = { _, _ -> },
    private val usePackageInstallerSession: Boolean = true,
    private val packageInstallerSessionLauncher: (Context, File, (Int, () -> Unit) -> Unit) -> ApkPackageInstallerOutcome =
        ApkPackageInstallerSession::launch,
) {
    private val manifestClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(MANIFEST_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(MANIFEST_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .callTimeout(MANIFEST_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(allowCleartextForTests)
        .build()

    private val downloadClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(DOWNLOAD_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(DOWNLOAD_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .callTimeout(0L, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(allowCleartextForTests)
        .build()

    private val downloadLock = Any()
    private var inFlightCheck: InFlightCheck? = null

    private class InFlightCheck(var trigger: AppUpdateTrigger) {
        val result = CompletableDeferred<AppUpdateCheckResult>()
    }

    private var downloadJob: Job? = null
    private var activeDownloadCall: Call? = null
    private var activePartFileName: String? = null
    private var activeDownloadRunId: Long = 0L
    private var activeDownloadIsPreDownload = false
    private var nextDownloadRunId: Long = 0L
    private var lastInstallLaunchAtEpochMs: Long = 0L
    private var lastConfirmationLaunchAtEpochMs: Long = 0L
    private var installRequestInProgress = false
    private var preferActionView = false
    private var hostInForeground = false
    private var pendingConfirmationSessionId: Int? = null
    private var pendingConfirmationIntent: Intent? = null
    private var autoResumeConfirmationOnForeground = false

    private fun bindClientToNetwork(base: OkHttpClient, network: Network?): OkHttpClient {
        if (network == null) return base
        return base.newBuilder()
            .socketFactory(network.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    network.getAllByName(hostname).toList()
            })
            .build()
    }

    private val updatesDir: File
        get() = File(cacheDir, APK_UPDATES_DIR_NAME)

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private fun buildInitialState(): AppUpdateUiState {
        val prefs = preferencesStore.preferences.value
        val manifestUrl = normalizeManifestUrl(manifestUrlProvider(), allowCleartextForTests)
        val cached = cachedRelease(manifestUrl)
        val status = restoreReadyApk(cached) ?: cached?.let(::statusForRelease) ?: AppUpdateStatus.Idle
        return AppUpdateUiState(
            isConfigured = manifestUrl != null,
            autoCheckEnabled = prefs.autoCheckEnabled,
            wifiPreDownloadEnabled = prefs.wifiPreDownloadEnabled,
            currentVersionName = currentVersionName,
            currentVersionCode = currentVersionCode,
            isDebugVariant = isDebugVariant,
            lastCheckedAtEpochMs = prefs.lastSuccessfulCheckAtEpochMs.takeIf { it > 0L },
            ignoredVersionCode = prefs.ignoredVersionCode.takeIf { it > 0L },
            status = status,
            discoveredRelease = cached,
            newerReleaseHint = cached?.let { newerHint(status, it) },
            recentReleases = cached?.let(::resolveHistoryEntries).orEmpty(),
            showDialog = false,
            postUpgradeBannerVersion = prefs.pendingUpgradeToastVersionName,
        )
    }

    fun setAutoCheckEnabled(enabled: Boolean) = synchronized(downloadLock) {
        preferencesStore.setAutoCheckEnabled(enabled)
        _state.update { it.copy(autoCheckEnabled = enabled) }
    }

    fun setWifiPreDownloadEnabled(enabled: Boolean) = synchronized(downloadLock) {
        preferencesStore.setWifiPreDownloadEnabled(enabled)
        _state.update { it.copy(wifiPreDownloadEnabled = enabled) }
        if (!enabled && activeDownloadIsPreDownload) cancelDownload()
        notifyPreDownloadStateChanged()
    }

    private fun notifyPreDownloadStateChanged() {
        runCatching { onPreDownloadStateChanged(_state.value) }
    }

    suspend fun preDownloadLatestIfEligible(network: Network? = null): Boolean = coroutineScope {
        val initial = _state.value
        if (!initial.isConfigured || !initial.wifiPreDownloadEnabled) return@coroutineScope false
        val manifestUrl = normalizeManifestUrl(manifestUrlProvider(), allowCleartextForTests)
        val prefs = preferencesStore.preferences.value
        val age = clockMillis() - prefs.lastSuccessfulCheckAtEpochMs
        if (initial.discoveredRelease == null || prefs.cachedManifestUrl != manifestUrl ||
            prefs.lastSuccessfulCheckAtEpochMs <= 0L || age !in 0 until minAutoCheckIntervalMs
        ) {
            if (checkForUpdates(AppUpdateTrigger.WIFI_PRE_DOWNLOAD, network = network) !is AppUpdateCheckResult.UpdateAvailable) {
                return@coroutineScope false
            }
        }
        val (job, runId, release) = synchronized(downloadLock) {
            val current = _state.value
            val ready = current.status as? AppUpdateStatus.ReadyToInstall
            if (ready != null && verifiedReadyFile(ready) == null) {
                discardPersistedApk()
                _state.update { it.copy(status = statusForRelease(it.discoveredRelease ?: ready.release)) }
            }
            val state = _state.value
            val latest = state.discoveredRelease
            if (!state.isConfigured || !state.wifiPreDownloadEnabled || !state.hasEligiblePreDownload ||
                latest == null || activeDownloadRunId != 0L || ExecutionMutex.isInstallHandoffActive()
            ) return@coroutineScope false
            val started = startDownloadLocked(latest, preDownloadScope = this, network = network)
                ?: return@coroutineScope false
            Triple(started.first, started.second, latest)
        }
        try {
            job.join()
        } finally {
            if (!currentCoroutineContext().isActive) {
                revertCancelledDownloadForRun(runId, release)
            }
        }
        (_state.value.status as? AppUpdateStatus.ReadyToInstall)?.release?.sha256 == release.sha256
    }

    suspend fun checkForUpdates(manual: Boolean): AppUpdateCheckResult = checkForUpdates(
        if (manual) AppUpdateTrigger.MANUAL else AppUpdateTrigger.FOREGROUND_RESUME,
    )

    suspend fun checkForUpdates(
        trigger: AppUpdateTrigger,
        network: Network? = null,
    ): AppUpdateCheckResult {
        val result = synchronized(downloadLock) {
            val active = inFlightCheck
            if (active != null) {
                if (trigger.priority > active.trigger.priority) active.trigger = trigger
                return@synchronized active.result
            }

            val manual = trigger == AppUpdateTrigger.MANUAL
            val forWifiPreDownload = trigger == AppUpdateTrigger.WIFI_PRE_DOWNLOAD
            val rawUrl = manifestUrlProvider()
            val manifestUrl = normalizeManifestUrl(rawUrl, allowCleartextForTests)
            if (manifestUrl == null) {
                if (rawUrl.isNotBlank() &&
                    (manual || preferencesStore.shouldRunAutoCheck(clockMillis(), minAutoCheckIntervalMs, forWifiPreDownload))
                ) preferencesStore.recordCheckFailure(clockMillis(), retryable = false)
                _state.update { it.copy(isConfigured = false) }
                if (manual) {
                    if (_state.value.activeRelease == null) {
                        _state.update {
                            it.copy(status = AppUpdateStatus.Error(UNCONFIGURED_MESSAGE, retryable = false))
                        }
                    }
                    diagnosticLog(LOG_CATEGORY, "check_unconfigured", "INFO", "manual=true")
                }
                notifyPreDownloadStateChanged()
                return AppUpdateCheckResult.NotConfigured(UNCONFIGURED_MESSAGE)
            }
            if (!manual && !preferencesStore.shouldRunAutoCheck(clockMillis(), minAutoCheckIntervalMs, forWifiPreDownload)) {
                return AppUpdateCheckResult.Skipped
            }

            val flight = InFlightCheck(trigger)
            val previousStatus = _state.value.status
            inFlightCheck = flight
            if (_state.value.activeRelease == null) {
                _state.update { it.copy(status = AppUpdateStatus.Checking, isConfigured = true) }
            }
            scope.async {
                val outcome = fetchCheckOutcome(manifestUrl, network)
                synchronized(downloadLock) {
                    val result = when (outcome) {
                        is ManifestCheck.Success -> applyManifest(outcome, manifestUrl, flight.trigger)
                        is ManifestCheck.Failure -> applyCheckFailure(outcome, previousStatus, flight.trigger)
                    }
                    inFlightCheck = null
                    flight.result.complete(result)
                }
            }.invokeOnCompletion { cause ->
                if (cause != null) synchronized(downloadLock) {
                    if (inFlightCheck === flight) {
                        inFlightCheck = null
                        _state.update {
                            if (it.status == AppUpdateStatus.Checking) it.copy(status = previousStatus) else it
                        }
                    }
                    flight.result.completeExceptionally(cause)
                }
            }
            flight.result
        }
        return result.await()
    }

    private sealed interface ManifestCheck {
        data class Success(val release: AppUpdateRelease, val rawJson: String, val etag: String?) : ManifestCheck
        data class Failure(val message: String, val retryable: Boolean) : ManifestCheck
    }

    private suspend fun fetchCheckOutcome(manifestUrl: String, network: Network? = null): ManifestCheck = try {
        fetchAndParseManifest(manifestUrl, useConditionalRequest = true, network = network)
    } catch (ce: CancellationException) {
        throw ce
    } catch (exc: AppUpdateManifestException) {
        diagnosticLog(LOG_CATEGORY, "check_manifest_invalid", "WARN", "reason=${exc.reasonCode}")
        ManifestCheck.Failure(exc.userMessage, retryable = false)
    } catch (exc: HttpStatusException) {
        diagnosticLog(LOG_CATEGORY, "check_http_error", "WARN", "code=${exc.statusCode}")
        val message = when (exc.statusCode) {
            404 -> "更新清单暂不可用（HTTP 404），请稍后再试"
            in 500..599 -> "更新服务暂时繁忙（HTTP ${exc.statusCode}），请稍后重试"
            else -> "检查更新失败（HTTP ${exc.statusCode}），请稍后重试"
        }
        ManifestCheck.Failure(message, retryable = exc.statusCode == 429 || exc.statusCode in 500..599)
    } catch (exc: IOException) {
        diagnosticLog(LOG_CATEGORY, "check_network_error", "WARN", "err=${exc.javaClass.simpleName}")
        ManifestCheck.Failure("网络连接失败，无法检查更新，请检查网络后重试", retryable = true)
    } catch (exc: Exception) {
        diagnosticLog(LOG_CATEGORY, "check_unexpected_error", "WARN", "err=${exc.javaClass.simpleName}")
        ManifestCheck.Failure("检查更新时发生异常，请稍后重试", retryable = true)
    }

    private fun applyCheckFailure(
        failure: ManifestCheck.Failure,
        previousStatus: AppUpdateStatus,
        trigger: AppUpdateTrigger,
    ): AppUpdateCheckResult.Error {
        preferencesStore.recordCheckFailure(clockMillis(), failure.retryable, retryJitterRatio())
        _state.update {
            if (it.status != AppUpdateStatus.Checking) return@update it
            val status = if (trigger == AppUpdateTrigger.MANUAL) {
                AppUpdateStatus.Error(failure.message, failure.retryable)
            } else {
                previousStatus
            }
            it.copy(status = status)
        }
        return AppUpdateCheckResult.Error(failure.message, failure.retryable)
    }

    private fun applyManifest(
        manifest: ManifestCheck.Success,
        manifestUrl: String,
        trigger: AppUpdateTrigger,
    ): AppUpdateCheckResult {
        val release = manifest.release
        val now = clockMillis()
        preferencesStore.recordManifestCheckSuccess(now, manifestUrl, manifest.etag, manifest.rawJson, release)
        val evaluation = evaluate(release)
        val ignoredCode = preferencesStore.preferences.value.ignoredVersionCode
        val ignored = !evaluation.isMandatory && ignoredCode == release.versionCode
        val history = resolveHistoryEntries(release)
        val current = _state.value
        val rolledBack = current.discoveredRelease?.let { release.versionCode < it.versionCode } == true
        if (rolledBack) discardPersistedApk()
        val status = when (val active = current.status) {
            is AppUpdateStatus.Downloading, is AppUpdateStatus.Verifying -> {
                if (!rolledBack) reconcilePersistedApk(release)
                active
            }
            is AppUpdateStatus.ReadyToInstall -> {
                if (rolledBack) statusForRelease(release)
                else reconcileReady(active, release).also {
                    if (it is AppUpdateStatus.ReadyToInstall) {
                        if (it.release.versionCode == release.versionCode) recordReadyApk(it, manifest.rawJson)
                    } else discardPersistedApk()
                }
            }
            else -> restoreReadyApk(release) ?: statusForRelease(release)
        }
        val showDialog = when {
            trigger.isBackground -> current.showDialog
            !evaluation.isUpdateAvailable -> current.showDialog &&
                (status is AppUpdateStatus.Downloading || status is AppUpdateStatus.Verifying)
            trigger == AppUpdateTrigger.MANUAL -> true
            else -> current.showDialog || !ignored
        }
        _state.update {
            it.copy(
                isConfigured = true,
                lastCheckedAtEpochMs = now,
                ignoredVersionCode = ignoredCode.takeIf { code -> code > 0L },
                discoveredRelease = release,
                status = status,
                newerReleaseHint = newerHint(status, release),
                showDialog = showDialog,
                recentReleases = history,
                pendingInstallAfterPermissionGrant = it.pendingInstallAfterPermissionGrant &&
                    status is AppUpdateStatus.ReadyToInstall,
                installFeedback = it.installFeedback.takeIf { status is AppUpdateStatus.ReadyToInstall },
            )
        }
        notifyPreDownloadStateChanged()
        if (!evaluation.isUpdateAvailable) {
            diagnosticLog(LOG_CATEGORY, "check_up_to_date", "INFO", "trigger=$trigger remote=${release.versionCode}")
            cancelAppUpdateNotifications()
            return AppUpdateCheckResult.UpToDate
        }
        diagnosticLog(LOG_CATEGORY, "check_update_available", "INFO",
            "trigger=$trigger remote=${release.versionCode} mandatory=${evaluation.isMandatory} ignored=$ignored")
        runCatching { onReleaseDiscovered(release, evaluation.isMandatory, trigger) }
        return AppUpdateCheckResult.UpdateAvailable(
            release, evaluation.isMandatory, ignoredByUser = ignored && trigger != AppUpdateTrigger.MANUAL,
        )
    }

    private fun evaluate(release: AppUpdateRelease): AppUpdateEvaluation =
        AppVersionComparator.evaluateUpdate(release, currentVersionName, currentVersionCode)

    private fun statusForRelease(release: AppUpdateRelease): AppUpdateStatus {
        val evaluation = evaluate(release)
        return if (evaluation.isUpdateAvailable) AppUpdateStatus.UpdateAvailable(release, evaluation.isMandatory)
        else AppUpdateStatus.UpToDate
    }

    private fun reconcileReady(
        ready: AppUpdateStatus.ReadyToInstall,
        discovered: AppUpdateRelease,
    ): AppUpdateStatus {
        val downloaded = ready.release
        if (isReadyAssetAllowed(downloaded.versionCode, downloaded.sha256, discovered) && verifiedReadyFile(ready) != null) {
            return if (downloaded.versionCode == discovered.versionCode) ready.copy(release = discovered)
            else ready
        }
        verifiedReadyFile(ready)?.let { runCatching { it.delete() } }
        return statusForRelease(discovered)
    }

    private fun isReadyAssetAllowed(versionCode: Long, sha256: String, discovered: AppUpdateRelease): Boolean =
        evaluate(discovered).isUpdateAvailable &&
            versionCode > currentVersionCode &&
            versionCode in discovered.minVersionCode..discovered.versionCode &&
            (discovered.versionCode != versionCode || discovered.sha256.equals(sha256, ignoreCase = true))

    private fun parseCachedRelease(json: String?): AppUpdateRelease? =
        json?.let { runCatching { AppUpdateManifestParser.parse(it, allowCleartextForTests) }.getOrNull() }

    private fun cachedRelease(manifestUrl: String?): AppUpdateRelease? {
        val prefs = preferencesStore.preferences.value
        return if (manifestUrl != null && manifestUrl == prefs.cachedManifestUrl) {
            parseCachedRelease(prefs.cachedManifestJson)
        } else null
    }

    private fun recordReadyApk(ready: AppUpdateStatus.ReadyToInstall, releaseJson: String?) {
        val release = ready.release
        preferencesStore.recordPreDownloadedApk(
            release.versionCode, release.sha256, ready.apkFilePath, release.minVersionCode, releaseJson,
        )
    }

    private fun managedApkFile(path: String): File? {
        val file = File(path)
        if (!file.isAbsolute || !file.name.endsWith(APK_SUFFIX)) return null
        return resolveExistingInUpdatesDir(file.name)?.takeIf { it.absolutePath == file.absolutePath }
    }

    private fun discardPersistedApk() {
        val path = preferencesStore.preferences.value.preDownloadedFilePath
        preferencesStore.clearPreDownloadedApk()
        managedApkFile(path)?.let { runCatching { it.delete() } }
    }

    private fun reconcilePersistedApk(discovered: AppUpdateRelease): File? {
        val prefs = preferencesStore.preferences.value
        val file = managedApkFile(prefs.preDownloadedFilePath)
        if (file != null && isReadyAssetAllowed(prefs.preDownloadedVersionCode, prefs.preDownloadedSha256, discovered)) {
            return file
        }
        discardPersistedApk()
        return null
    }

    private fun restoreReadyApk(discovered: AppUpdateRelease?): AppUpdateStatus.ReadyToInstall? {
        val prefs = preferencesStore.preferences.value
        if (discovered == null) {
            discardPersistedApk()
            return null
        }
        val file = reconcilePersistedApk(discovered) ?: return null
        val release = if (discovered.versionCode == prefs.preDownloadedVersionCode) discovered
        else parseCachedRelease(prefs.preDownloadedReleaseJson)
        if (release == null || release.versionCode != prefs.preDownloadedVersionCode ||
            !release.sha256.equals(prefs.preDownloadedSha256, ignoreCase = true) ||
            file.length() > maxApkBytes ||
            !runCatching { computeFileSha256Hex(file).equals(release.sha256, ignoreCase = true) }.getOrDefault(false)
        ) {
            discardPersistedApk()
            return null
        }
        return AppUpdateStatus.ReadyToInstall(release, file.absolutePath).also {
            if (release == discovered) recordReadyApk(it, prefs.cachedManifestJson)
        }
    }

    private fun newerHint(status: AppUpdateStatus, discovered: AppUpdateRelease): AppUpdateRelease? =
        discovered.takeIf { status is AppUpdateStatus.ReadyToInstall && it.versionCode > status.release.versionCode }

    private fun verifiedReadyFile(ready: AppUpdateStatus.ReadyToInstall): File? = managedApkFile(ready.apkFilePath)

    /**
     * 开始流式下载当前已发现的更新包，下载完成后自动进行 SHA-256 严格校验并清理历史旧包。
     */
    fun startDownload() = synchronized(downloadLock) {
        if (activeDownloadRunId != 0L || ExecutionMutex.isInstallHandoffActive()) return
        val currentStatus = _state.value.status
        val release = when (currentStatus) {
            is AppUpdateStatus.UpdateAvailable -> currentStatus.release
            is AppUpdateStatus.Error -> currentStatus.release ?: return
            is AppUpdateStatus.ReadyToInstall -> {
                val newer = _state.value.newerReleaseHint
                if (newer != null) {
                    newer
                } else if (verifiedReadyFile(currentStatus) != null) {
                    _state.update { it.copy(showDialog = true) }
                    return
                } else {
                    currentStatus.release
                }
            }
            is AppUpdateStatus.Downloading,
            is AppUpdateStatus.Verifying,
            AppUpdateStatus.Idle,
            AppUpdateStatus.Checking,
            AppUpdateStatus.UpToDate -> return
        }
        startDownloadLocked(release)
        Unit
    }

    private fun startDownloadLocked(
        release: AppUpdateRelease,
        preDownloadScope: CoroutineScope? = null,
        network: Network? = null,
    ): Pair<Job, Long>? {
        val isPreDownload = preDownloadScope != null
        val validatedUrl = AppUpdateManifestParser.validateDownloadUrl(
            raw = release.downloadUrl,
            allowCleartext = allowCleartextForTests,
        )
        if (validatedUrl == null) {
            _state.update {
                it.copy(
                    status = AppUpdateStatus.Error(
                        message = "更新包下载地址不安全（仅支持 HTTPS），已拦截下载",
                        retryable = false,
                        release = release,
                    ),
                    showDialog = it.showDialog || !isPreDownload,
                )
            }
            diagnosticLog(LOG_CATEGORY, "download_blocked_url", "WARN", "version=${release.versionName}")
            return null
        }

        if (release.fileSize > maxApkBytes) {
            _state.update {
                it.copy(
                    status = AppUpdateStatus.Error(
                        message = SIZE_LIMIT_EXCEEDED_MESSAGE,
                        retryable = false,
                        release = release,
                    ),
                    showDialog = it.showDialog || !isPreDownload,
                )
            }
            diagnosticLog(LOG_CATEGORY, "download_blocked_size", "WARN", "version=${release.versionName}")
            return null
        }

        val runId = ++nextDownloadRunId
        activeDownloadRunId = runId
        activeDownloadIsPreDownload = isPreDownload
        val releaseJson = preferencesStore.preferences.value.cachedManifestJson
        val safeVersion = sanitizeVersionForFileName(release.versionName)
        val partName = "FlameContractor-$safeVersion-$runId$APK_PART_SUFFIX"
        activePartFileName = partName

        val initialTotal = release.fileSize.coerceAtLeast(0L)
        _state.update {
            it.copy(
                status = AppUpdateStatus.Downloading(
                    release = release,
                    downloadedBytes = 0L,
                    totalBytes = initialTotal,
                    progressPercent = if (initialTotal > 0L) 0 else null,
                ),
                showDialog = it.showDialog || !isPreDownload,
                pendingInstallAfterPermissionGrant = false,
                newerReleaseHint = null,
                installFeedback = null,
            )
        }

        val job = (preDownloadScope ?: scope).launch(Dispatchers.IO) {
            executeDownloadPipeline(
                runId = runId,
                release = release,
                downloadUrl = validatedUrl,
                safeVersion = safeVersion,
                releaseJson = releaseJson,
                network = network,
            )
        }
        downloadJob = job
        return job to runId
    }

    private fun revertCancelledDownloadForRun(runId: Long, release: AppUpdateRelease) {
        synchronized(downloadLock) {
            if (activeDownloadRunId != runId) return
            activeDownloadRunId = 0L
            activeDownloadIsPreDownload = false
            activeDownloadCall?.cancel()
            activeDownloadCall = null
            activePartFileName?.let { resolveInUpdatesDir(it)?.let(::deletePartFile) }
            activePartFileName = null
            downloadJob = null
            val current = _state.value
            val targetRelease = current.discoveredRelease ?: release
            val restored = restoreReadyApk(targetRelease) ?: statusForRelease(targetRelease)
            _state.update {
                it.copy(
                    status = restored,
                    newerReleaseHint = newerHint(restored, targetRelease),
                    pendingInstallAfterPermissionGrant = false,
                )
            }
            diagnosticLog(LOG_CATEGORY, "download_cancelled", "INFO", "version=${release.versionName}")
        }
    }

    /**
     * 取消正在进行的下载任务并立即清理 `.part` 临时文件，回退到可重新下载状态。
     */
    fun cancelDownload() = synchronized(downloadLock) {
        val current = _state.value
        if (current.status !is AppUpdateStatus.Downloading && current.status !is AppUpdateStatus.Verifying) return
        val release = current.discoveredRelease ?: current.activeRelease ?: return

        activeDownloadRunId = 0L
        activeDownloadIsPreDownload = false
        activeDownloadCall?.cancel()
        downloadJob?.cancel()
        activePartFileName?.let { resolveInUpdatesDir(it)?.let(::deletePartFile) }
        activeDownloadCall = null
        downloadJob = null
        activePartFileName = null

        val status = restoreReadyApk(release) ?: statusForRelease(release)
        _state.update { it.copy(
            status = status, newerReleaseHint = newerHint(status, release), pendingInstallAfterPermissionGrant = false,
        ) }
        diagnosticLog(LOG_CATEGORY, "download_cancelled", "INFO", "version=${release.versionName}")
    }

    /**
     * 忽略当前更新版本（仅非强制更新生效；强制更新严禁忽略）。
     */
    fun ignoreCurrentUpdate() = synchronized(downloadLock) {
        val current = _state.value
        val release = current.discoveredRelease?.takeIf { evaluate(it).isUpdateAvailable }
            ?: current.activeRelease ?: return
        if (current.isMandatoryUpdate || evaluate(release).isMandatory) {
            return
        }
        if (current.status is AppUpdateStatus.Downloading || current.status is AppUpdateStatus.Verifying) {
            cancelDownload()
        }
        preferencesStore.setIgnoredVersionCode(release.versionCode)
        cancelAppUpdateNotifications()
        _state.update {
            it.copy(
                ignoredVersionCode = release.versionCode,
                showDialog = false,
                pendingInstallAfterPermissionGrant = false,
            )
        }
        notifyPreDownloadStateChanged()
        diagnosticLog(
            LOG_CATEGORY,
            "update_ignored",
            "INFO",
            "version=${release.versionName}(${release.versionCode})",
        )
    }

    /**
     * 关闭更新弹窗：
     * - 非下载/校验中默认允许关闭；
     * - 下载/校验中默认保持弹窗避免误触丢失进度，传入 `allowDuringDownload = true` 时允许后台继续下载。
     */
    fun dismissDialog(allowDuringDownload: Boolean = false) = synchronized(downloadLock) {
        val currentStatus = _state.value.status
        val isBusy = currentStatus is AppUpdateStatus.Downloading || currentStatus is AppUpdateStatus.Verifying
        if (isBusy && !allowDuringDownload) {
            return
        }
        _state.update {
            it.copy(
                showDialog = false,
                pendingInstallAfterPermissionGrant = false,
                installFeedback = null,
            )
        }
    }

    /**
     * 设置页点击“发现新版本”或后台下载入口时重新弹出更新 BottomSheet。
     */
    fun reopenUpdateDialog() = synchronized(downloadLock) {
        if (_state.value.hasAvailableUpdate) {
            _state.update { it.copy(showDialog = true) }
        }
    }

    /**
     * 从应用直连更新源加载最近版本历史更新日志（免代理直连 `latest.json`），
     * 仅更新 `recentReleases` 缓存，不修改 `status` 与 `showDialog`。
     */
    suspend fun loadRecentReleases(
        forceRefresh: Boolean = false,
    ): Result<List<AppUpdateReleaseHistoryItem>> {
        val cached = _state.value.recentReleases
        if (!forceRefresh && cached.isNotEmpty()) {
            return Result.success(cached)
        }
        val manifestUrl = normalizeManifestUrl(manifestUrlProvider(), allowCleartextForTests)
            ?: return Result.failure(IllegalStateException(UNCONFIGURED_MESSAGE))

        return try {
            val release = fetchAndParseManifest(manifestUrl).release
            val entries = resolveHistoryEntries(release)
            _state.update {
                it.copy(
                    isConfigured = true,
                    recentReleases = entries,
                )
            }
            Result.success(entries)
        } catch (ce: CancellationException) {
            throw ce
        } catch (exc: AppUpdateManifestException) {
            Result.failure(IllegalStateException(exc.userMessage, exc))
        } catch (exc: HttpStatusException) {
            val msg = when (exc.statusCode) {
                404 -> "历史更新清单暂不可用（HTTP 404），请稍后再试"
                in 500..599 -> "更新服务暂时繁忙（HTTP ${exc.statusCode}），请稍后重试"
                else -> "加载历史更新失败（HTTP ${exc.statusCode}），请稍后重试"
            }
            Result.failure(IllegalStateException(msg, exc))
        } catch (exc: IOException) {
            Result.failure(IllegalStateException("网络连接失败，请检查网络后重试", exc))
        } catch (exc: Throwable) {
            Result.failure(IllegalStateException("加载历史更新失败，请稍后重试", exc))
        }
    }

    private fun resolveHistoryEntries(release: AppUpdateRelease): List<AppUpdateReleaseHistoryItem> {
        if (release.recentReleases.isNotEmpty()) {
            return release.recentReleases
        }
        val fallbackChangelog = release.changelog.trim()
        if (fallbackChangelog.isNotEmpty()) {
            return listOf(
                AppUpdateReleaseHistoryItem(
                    versionName = release.versionName,
                    versionCode = release.versionCode,
                    publishedAt = release.publishedAt,
                    changelog = fallbackChangelog,
                ),
            )
        }
        return emptyList()
    }

    suspend fun installReadyApk(context: Context): AppUpdateInstallOutcome = requestSafeInstall(context)

    suspend fun requestSafeInstall(
        context: Context,
        ignoreImminentAlarmWarning: Boolean = false,
    ): AppUpdateInstallOutcome {
        val (ready, verifiedFile, trySession) = synchronized(downloadLock) {
            if (installRequestInProgress) {
                return showInstallOutcome(AppUpdateInstallOutcome.BusySending(ExecutionMutex.INSTALL_HANDOFF_MESSAGE))
            }
            val ready = _state.value.status as? AppUpdateStatus.ReadyToInstall
                ?: return showInstallOutcome(AppUpdateInstallOutcome.Failed("安装包尚未下载完成，请先下载更新"))
            val file = verifiedReadyFile(ready) ?: return showInstallOutcome(failInvalidApk(ready))
            if (!canRequestPackageInstalls(context)) {
                _state.update { it.copy(canInstallPackages = false) }
                diagnosticLog(LOG_CATEGORY, "install_perm_needed", "INFO", "version=${ready.release.versionName}")
                return showInstallOutcome(AppUpdateInstallOutcome.NeedsUnknownSourcesPermission)
            }
            _state.update { it.copy(canInstallPackages = true) }
            armInstallHandoff(ignoreImminentAlarmWarning)?.let { return showInstallOutcome(it) }
            installRequestInProgress = true
            lastInstallLaunchAtEpochMs = 0L
            lastConfirmationLaunchAtEpochMs = 0L
            showInstallOutcome(AppUpdateInstallOutcome.Launched)
            Triple(ready, file, usePackageInstallerSession && !preferActionView)
        }
        var launched = false
        try {
            val verified = withContext(Dispatchers.IO) {
                verifiedFile.length() <= maxApkBytes && runCatching {
                    computeFileSha256Hex(verifiedFile).equals(ready.release.sha256, ignoreCase = true)
                }.getOrDefault(false)
            }
            if (!verified) return synchronized(downloadLock) { showInstallOutcome(failInvalidApk(ready)) }

            if (trySession) {
                val sessionOutcome = withContext(Dispatchers.IO) {
                    val caller = currentCoroutineContext()
                    try {
                        packageInstallerSessionLauncher(context, verifiedFile) { sessionId, commit ->
                            caller.ensureActive()
                            synchronized(downloadLock) {
                                check(canLaunchArmedInstall(ready)) { "Install handoff or APK is no longer valid" }
                                preferencesStore.setInstallSessionId(sessionId)
                                try {
                                    commit()
                                } catch (exc: Exception) {
                                    preferencesStore.setInstallSessionId(null)
                                    throw exc
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (exc: Exception) {
                        ApkPackageInstallerOutcome.SessionUnavailable(exc.javaClass.simpleName)
                    }
                }
                when (sessionOutcome) {
                    is ApkPackageInstallerOutcome.SessionCommitted -> {
                        launched = true
                        diagnosticLog(LOG_CATEGORY, "pkg_install_committed", "INFO", "id=${sessionOutcome.sessionId}")
                        return AppUpdateInstallOutcome.Launched
                    }
                    is ApkPackageInstallerOutcome.SessionUnavailable ->
                        diagnosticLog(LOG_CATEGORY, "pkg_install_unavailable", "WARN", "reason=${sessionOutcome.reason}")
                }
            }

            return synchronized(downloadLock) {
                if (!canLaunchArmedInstall(ready)) {
                    showInstallOutcome(AppUpdateInstallOutcome.Failed("安装预约已失效或更新包已变更，请重新安装"))
                } else {
                    // The caller's dispatcher is also used by the ActivityResultLauncher.
                    lastInstallLaunchAtEpochMs = clockMillis()
                    installerLauncher(context, verifiedFile)
                    launched = true
                    diagnosticLog(LOG_CATEGORY, "install_launched", "INFO", "version=${ready.release.versionName}")
                    AppUpdateInstallOutcome.Launched
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (exc: Exception) {
            diagnosticLog(LOG_CATEGORY, "install_launch_failed", "ERROR", "err=${exc.javaClass.simpleName}")
            return showInstallOutcome(
                AppUpdateInstallOutcome.Failed("无法拉起系统安装器，请检查系统安装权限或前往发布页手动安装"),
            )
        } finally {
            synchronized(downloadLock) {
                installRequestInProgress = false
                if (!launched && preferencesStore.preferences.value.installSessionId == null) releaseInstallHandoff()
            }
        }
    }

    private fun canLaunchArmedInstall(ready: AppUpdateStatus.ReadyToInstall): Boolean {
        val current = _state.value.status as? AppUpdateStatus.ReadyToInstall
        return ExecutionMutex.isInstallHandoffActive() && current?.apkFilePath == ready.apkFilePath &&
            current.release.sha256 == ready.release.sha256 && verifiedReadyFile(current) != null
    }

    private fun failInvalidApk(ready: AppUpdateStatus.ReadyToInstall): AppUpdateInstallOutcome.Failed {
        val message = "缓存的安装包已失效，请重新下载"
        if ((_state.value.status as? AppUpdateStatus.ReadyToInstall)?.apkFilePath == ready.apkFilePath) {
            discardPersistedApk()
            _state.update { it.copy(status = AppUpdateStatus.Error(message, release = ready.release)) }
        }
        return AppUpdateInstallOutcome.Failed(message)
    }

    private fun showInstallOutcome(outcome: AppUpdateInstallOutcome): AppUpdateInstallOutcome {
        _state.update {
            it.copy(
                pendingInstallAfterPermissionGrant = outcome == AppUpdateInstallOutcome.NeedsUnknownSourcesPermission,
                installFeedback = when (outcome) {
                    AppUpdateInstallOutcome.Launched, AppUpdateInstallOutcome.NeedsUnknownSourcesPermission -> null
                    else -> outcome
                },
            )
        }
        return outcome
    }

    private fun armInstallHandoff(ignoreImminentAlarmWarning: Boolean): AppUpdateInstallOutcome? {
        val now = System.currentTimeMillis()
        var imminentAlarm: AppUpdateInstallOutcome.ImminentAlarmWarning? = null
        return try {
            val armed = ExecutionMutex.armInstallHandoffIfIdle(owner = "app_update_install", nowMs = now) {
                if (!ignoreImminentAlarmWarning) {
                    val untilWake = nextScheduledWakeAtEpochMs()?.minus(now)
                    if (untilWake != null && untilWake in 0L..60_000L) {
                        imminentAlarm = AppUpdateInstallOutcome.ImminentAlarmWarning((untilWake + 999L) / 1_000L)
                    }
                }
                imminentAlarm == null
            }
            if (armed) null else imminentAlarm ?: AppUpdateInstallOutcome.BusySending(
                if (ExecutionMutex.isInstallHandoffActive()) ExecutionMutex.INSTALL_HANDOFF_MESSAGE
                else "当前正在执行续火、扫描或登录，请等待完成后再安装",
            )
        } catch (exc: Exception) {
            diagnosticLog(LOG_CATEGORY, "install_handoff_failed", "ERROR", "err=${exc.javaClass.simpleName}")
            AppUpdateInstallOutcome.Failed("无法预约安装，请稍后重试")
        }
    }

    fun createUnknownSourcesSettingsIntent(context: Context): Intent =
        Companion.createUnknownSourcesSettingsIntent(context)

    fun refreshInstallPermissionState(context: Context): Boolean = synchronized(downloadLock) {
        val allowed = canRequestPackageInstalls(context)
        _state.update { it.copy(canInstallPackages = allowed) }
        allowed
    }

    /**
     * 供设置页主动唤醒「允许安装未知应用」系统授权页：
     * 显式保持 `pendingInstallAfterPermissionGrant = false`，返回前台时仅刷新授权状态而不自动弹安装器。
     */
    fun openUnknownSourcesPermissionSettings(context: Context): Boolean {
        synchronized(downloadLock) {
            val allowed = canRequestPackageInstalls(context)
            _state.update {
                it.copy(
                    canInstallPackages = allowed,
                    pendingInstallAfterPermissionGrant = false,
                )
            }
        }
        val launched = runCatching {
            context.startActivity(createUnknownSourcesSettingsIntent(context))
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
        diagnosticLog(LOG_CATEGORY, "install_perm_settings", "INFO", "launched=$launched")
        return launched
    }

    fun setHostForeground(inForeground: Boolean) = synchronized(downloadLock) {
        hostInForeground = inForeground
    }

    /**
     * 宿主界面回到前台时：
     * 1) 若存在因后台 BAL 限制暂存的 PackageInstaller 确认 Intent，优先在前台上下文续接确认（失效则撤销并提示兜底重试）；
     * 2) 否则仅续接「授权未知来源后的待安装状态」；
     * 严禁仅因用户切回主界面而提前解除安装互斥锁，避免后台系统安装器仍打开时触发续火并被换包中断。
     */
    suspend fun onHostResumed(context: Context): AppUpdateInstallOutcome? {
        val shouldAutoResume = synchronized(downloadLock) {
            hostInForeground = true
            val allowed = canRequestPackageInstalls(context)
            _state.update { it.copy(canInstallPackages = allowed) }
            val auto = autoResumeConfirmationOnForeground
            autoResumeConfirmationOnForeground = false
            auto
        }
        if (shouldAutoResume) {
            resumePendingInstallConfirmation(context)?.let { return it }
        }
        if (!_state.value.pendingInstallAfterPermissionGrant) return null
        return requestSafeInstall(context).takeUnless { it == AppUpdateInstallOutcome.NeedsUnknownSourcesPermission }
    }

    fun resumePendingInstallConfirmation(context: Context): AppUpdateInstallOutcome? {
        val (sessionId, pendingIntent) = synchronized(downloadLock) {
            val activeSession = preferencesStore.preferences.value.installSessionId ?: return null
            val pendingId = pendingConfirmationSessionId
            val intent = pendingConfirmationIntent
            if (pendingId == null || pendingId != activeSession || intent == null) return null
            if (!isInstallSessionAlive(activeSession)) {
                pendingConfirmationSessionId = null
                pendingConfirmationIntent = null
                preferActionView = true
                releaseInstallHandoff()
                preferencesStore.setInstallSessionId(null)
                _state.update { it.copy(pendingInstallConfirmation = false) }
                return showInstallOutcome(
                    AppUpdateInstallOutcome.Failed("系统安装确认已失效，请点击重试使用系统安装界面"),
                )
            }
            activeSession to Intent(intent)
        }
        return try {
            synchronized(downloadLock) {
                lastConfirmationLaunchAtEpochMs = clockMillis()
            }
            context.startActivity(pendingIntent)
            AppUpdateInstallOutcome.Launched
        } catch (exc: Exception) {
            runCatching { abandonInstallSession(sessionId) }
            onPackageInstallerSessionResult(
                PackageInstaller.STATUS_FAILURE,
                "Foreground confirmation failed (${exc.javaClass.simpleName})",
                sessionId,
            )
            _state.value.installFeedback
        }
    }

    /**
     * 仅在同任务栈拉起的系统安装器明确返回结果（且非 OEM singleTask 瞬时假取消）时解除安装互斥锁；
     * 若安装器被系统剥离任务栈或未返回结果，则由 2 分钟 TTL 或 MY_PACKAGE_REPLACED 兜底解除。
     */
    fun onInstallActivityResult(resultCode: Int): Boolean = synchronized(downloadLock) {
        if (installRequestInProgress || preferencesStore.preferences.value.installSessionId != null) return false
        if (!ExecutionMutex.isInstallHandoffActive()) return false
        val launchedAt = lastInstallLaunchAtEpochMs
        val elapsedMs = if (launchedAt > 0L) clockMillis() - launchedAt else Long.MAX_VALUE
        if (resultCode == Activity.RESULT_CANCELED && elapsedMs in 0L until MIN_INSTALLER_RESULT_GUARD_MS) {
            diagnosticLog(
                LOG_CATEGORY,
                "install_result_deferred",
                "INFO",
                "elapsedMs=$elapsedMs",
            )
            return false
        }
        lastInstallLaunchAtEpochMs = 0L
        releaseInstallHandoff()
        true
    }

    internal fun onPackageInstallerPendingUserAction(
        sessionId: Int,
        confirmationIntent: Intent?,
        startActivity: (Intent) -> Unit,
    ): Boolean {
        val launchTarget = synchronized(downloadLock) {
            if (sessionId != preferencesStore.preferences.value.installSessionId ||
                !ExecutionMutex.isInstallHandoffActive()
            ) {
                return false
            }
            if (confirmationIntent == null) {
                return false
            }
            pendingConfirmationSessionId = sessionId
            pendingConfirmationIntent = Intent(confirmationIntent)
            autoResumeConfirmationOnForeground = !hostInForeground
            _state.update { it.copy(pendingInstallConfirmation = true) }
            if (hostInForeground) Intent(confirmationIntent) else null
        }
        if (launchTarget != null) {
            synchronized(downloadLock) {
                lastConfirmationLaunchAtEpochMs = clockMillis()
            }
            startActivity(launchTarget)
        } else {
            // 宿主当前处于后台：严禁盲目后台 startActivity 被 Android 10-15 BAL 静默吞掉；
            // 保留待确认 Intent 并发通知引导用户回到前台，onHostResumed 将立即续接确认页。
            val ver = _state.value.activeRelease?.versionName
            runCatching { onInstallConfirmationPendingInBackground(ver) }
            diagnosticLog(LOG_CATEGORY, "install_confirm_deferred_background", "INFO", "session=$sessionId")
        }
        return true
    }

    internal fun launchPackageInstallerConfirmation(sessionId: Int, launch: () -> Boolean): Boolean =
        synchronized(downloadLock) {
            if (sessionId != preferencesStore.preferences.value.installSessionId ||
                !ExecutionMutex.isInstallHandoffActive()
            ) return false
            launch()
        }

    fun onPackageInstallerSessionResult(
        status: Int,
        statusMessage: String?,
        sessionId: Int? = null,
    ) = synchronized(downloadLock) {
        if (sessionId != null && sessionId != preferencesStore.preferences.value.installSessionId) return@synchronized
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) return@synchronized
        val confirmLaunchedAt = lastConfirmationLaunchAtEpochMs
        val elapsedSinceConfirm = if (confirmLaunchedAt > 0L) clockMillis() - confirmLaunchedAt else -1L
        lastConfirmationLaunchAtEpochMs = 0L
        pendingConfirmationSessionId = null
        pendingConfirmationIntent = null
        autoResumeConfirmationOnForeground = false
        preferencesStore.setInstallSessionId(null)
        _state.update { it.copy(pendingInstallConfirmation = false) }
        releaseInstallHandoff()
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                cancelAppUpdateNotifications()
                _state.update { it.copy(installFeedback = null) }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                val instantBlocked = elapsedSinceConfirm in 0L until INSTANT_ABORT_FALLBACK_THRESHOLD_MS
                if (instantBlocked) {
                    preferActionView = true
                    diagnosticLog(
                        LOG_CATEGORY,
                        "pkg_install_fallback",
                        "WARN",
                        "status=$status elapsedMs=$elapsedSinceConfirm",
                    )
                    showInstallOutcome(
                        AppUpdateInstallOutcome.Failed("当前系统未弹出会话安装页，请再点一次「立即安装更新」切换系统安装器"),
                    )
                } else {
                    diagnosticLog(LOG_CATEGORY, "pkg_install_cancelled", "INFO", "status=$status")
                    showInstallOutcome(AppUpdateInstallOutcome.Cancelled)
                }
            }
            else -> {
                preferActionView = true
                diagnosticLog(
                    LOG_CATEGORY,
                    "pkg_install_failed",
                    "WARN",
                    "status=$status reason=${statusMessage.orEmpty().take(240)}",
                )
                showInstallOutcome(
                    AppUpdateInstallOutcome.Failed("系统更新安装失败，请重试以使用系统安装界面"),
                )
            }
        }
    }

    private fun releaseInstallHandoff() {
        if (ExecutionMutex.clearInstallHandoff()) onInstallHandoffCancelled()
    }

    fun clearInstallFeedback() {
        _state.update { it.copy(installFeedback = null) }
    }

    fun handleUpgradeCompletedIfNeeded(packageReplaced: Boolean = false) = synchronized(downloadLock) {
        val previousCode = preferencesStore.preferences.value.lastSeenInstalledVersionCode
        if (previousCode >= currentVersionCode) {
            if (packageReplaced) ExecutionMutex.clearInstallHandoff()
            return
        }
        // PackageManager timestamps identify an existing installation when migrating old preferences.
        val upgraded = previousCode > 0L || hasPreviousInstall()
        if (upgraded) {
            ExecutionMutex.clearInstallHandoff()
            cancelAppUpdateNotifications()
            cleanupStaleApks()
        }
        val banner = currentVersionName.takeIf { upgraded }
        preferencesStore.recordInstalledVersion(currentVersionCode, banner)
        _state.update { it.copy(postUpgradeBannerVersion = banner) }
    }

    fun dismissPostUpgradeBanner() = synchronized(downloadLock) {
        preferencesStore.clearPendingUpgradeToast()
        _state.update { it.copy(postUpgradeBannerVersion = null) }
    }

    suspend fun openUpdateFromNotification(): AppUpdateCheckResult? {
        val hasDiscoveredRelease = synchronized(downloadLock) {
            val current = _state.value
            val discovered = current.discoveredRelease
                ?: cachedRelease(normalizeManifestUrl(manifestUrlProvider(), allowCleartextForTests))
            if (discovered != null && evaluate(discovered).isUpdateAvailable) {
                when (val status = current.status) {
                    is AppUpdateStatus.Downloading, is AppUpdateStatus.Verifying -> Unit
                    else -> {
                        val ready = (status as? AppUpdateStatus.ReadyToInstall)?.takeIf { verifiedReadyFile(it) != null }
                            ?: restoreReadyApk(discovered)
                        val newStatus = ready ?: statusForRelease(discovered)
                        _state.update {
                            it.copy(
                                status = newStatus,
                                discoveredRelease = discovered,
                                newerReleaseHint = newerHint(newStatus, discovered),
                                recentReleases = resolveHistoryEntries(discovered),
                            )
                        }
                    }
                }
                reopenUpdateDialog()
                true
            } else false
        }
        return if (hasDiscoveredRelease) null else checkForUpdates(AppUpdateTrigger.MANUAL)
    }

    /**
     * 清理 `cacheDir/apk_updates/` 下的历史旧 `.apk` 与残留 `.part` 文件（保留当前就绪或正在下载的文件）。
     * 返回实际删除的文件数量。
     */
    fun cleanupStaleApks(): Int = synchronized(downloadLock) {
        try {
            val dir = updatesDir
            if (!dir.isDirectory || dir.canonicalFile.parentFile != cacheDir.canonicalFile) return 0
            val keepApkName = managedApkFile(preferencesStore.preferences.value.preDownloadedFilePath)?.name
            val keepPartName = activePartFileName

            val files = dir.listFiles() ?: return 0
            var deleted = 0
            for (file in files) {
                if (!file.isFile) continue
                val name = file.name
                val isManagedFile = name.endsWith(APK_SUFFIX) || name.endsWith(APK_PART_SUFFIX)
                if (!isManagedFile) continue
                if (name == keepApkName || name == keepPartName) continue
                if (file.delete()) {
                    deleted++
                }
            }
            if (deleted > 0) {
                diagnosticLog(LOG_CATEGORY, "cleanup_stale_apks", "INFO", "deleted=$deleted")
            }
            deleted
        } catch (_: Throwable) {
            0
        }
    }

    private suspend fun fetchAndParseManifest(
        manifestUrl: String,
        useConditionalRequest: Boolean = false,
        network: Network? = null,
    ): ManifestCheck.Success = withContext(Dispatchers.IO) {
        val prefs = preferencesStore.preferences.value
        val cachedJson = prefs.cachedManifestJson?.takeIf {
            useConditionalRequest && prefs.cachedManifestUrl == manifestUrl
        }
        val cachedRelease = cachedJson?.let {
            runCatching { AppUpdateManifestParser.parse(it, allowCleartextForTests) }.getOrNull()
        }
        val etag = prefs.cachedManifestEtag?.takeIf { cachedRelease != null && it.isNotBlank() }
        val request = Request.Builder()
            .url(manifestUrl)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .apply { if (etag != null) header("If-None-Match", etag) }
            .get()
            .build()

        bindClientToNetwork(manifestClient, network).newCall(request).execute().use { response ->
            if (!allowCleartextForTests && !response.request.url.isHttps) {
                throw AppUpdateManifestException(
                    userMessage = "更新源链接被重定向到非 HTTPS 地址，已拦截",
                    reasonCode = "insecure_redirect",
                    retryable = false,
                )
            }
            if (response.code == 304) {
                val responseTag = response.header("ETag")
                if (etag == null || cachedJson == null || cachedRelease == null ||
                    (responseTag != null && responseTag.removePrefix("W/") != etag.removePrefix("W/"))
                ) {
                    throw AppUpdateManifestException(
                        userMessage = "更新源未返回清单，且本地没有对应缓存，请稍后重试",
                        reasonCode = "manifest_cache_missing",
                    )
                }
                return@withContext ManifestCheck.Success(cachedRelease, cachedJson, responseTag ?: etag)
            }
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code)
            }
            val body = response.body ?: throw AppUpdateManifestException(
                userMessage = "更新清单响应为空，请稍后重试",
                reasonCode = "empty_body",
            )
            val declaredLen = body.contentLength()
            if (declaredLen > AppUpdateManifestParser.MAX_MANIFEST_BYTES) {
                throw AppUpdateManifestException(
                    userMessage = "更新清单体积异常，已拦截解析",
                    reasonCode = "manifest_too_large",
                    retryable = false,
                )
            }
            val rawBytes = readBoundedBytes(
                input = body.byteStream(),
                maxBytes = AppUpdateManifestParser.MAX_MANIFEST_BYTES,
            ) ?: throw AppUpdateManifestException(
                userMessage = "更新清单体积异常，已拦截解析",
                reasonCode = "manifest_too_large",
                retryable = false,
            )
            val rawText = rawBytes.toString(Charsets.UTF_8)
            ManifestCheck.Success(
                AppUpdateManifestParser.parse(rawText, allowCleartextForTests),
                rawText,
                response.header("ETag"),
            )
        }
    }

    private suspend fun executeDownloadPipeline(
        runId: Long,
        release: AppUpdateRelease,
        downloadUrl: String,
        safeVersion: String,
        releaseJson: String?,
        network: Network? = null,
    ) {
        val dir = updatesDir
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            setDownloadError(runId, release, "无法创建更新缓存目录，请检查存储空间后重试", retryable = true)
            clearActiveDownloadHandles(runId)
            return
        }

        val baseName = "FlameContractor-$safeVersion$APK_SUFFIX"
        val savedName = File(preferencesStore.preferences.value.preDownloadedFilePath).name
        val targetName = if (savedName == baseName) "FlameContractor-$safeVersion-$runId$APK_SUFFIX" else baseName
        val partName = "FlameContractor-$safeVersion-$runId$APK_PART_SUFFIX"
        val targetFile = resolveInUpdatesDir(targetName)
        val partFile = resolveInUpdatesDir(partName)
        if (targetFile == null || partFile == null) {
            setDownloadError(runId, release, "更新包文件路径异常，已拦截下载", retryable = false)
            clearActiveDownloadHandles(runId)
            return
        }

        val call = bindClientToNetwork(downloadClient, network).newCall(
            Request.Builder()
                .url(downloadUrl)
                .header("Accept", "*/*")
                .get()
                .build(),
        )
        synchronized(downloadLock) {
            if (activeDownloadRunId != runId) {
                return
            }
            activeDownloadCall = call
        }

        runCatching { if (partFile.exists()) partFile.delete() }

        var succeeded = false
        try {
            val downloadedBytes = withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    currentCoroutineContext().ensureActive()
                    if (!isCurrentDownloadRun(runId)) {
                        throw CancellationException("Download superseded or cancelled")
                    }
                    if (!allowCleartextForTests && !response.request.url.isHttps) {
                        throw DownloadSecurityException("安装包下载被重定向到非 HTTPS 地址，已拦截")
                    }
                    if (!response.isSuccessful) {
                        throw HttpStatusException(response.code)
                    }
                    val body = response.body ?: throw IOException("Empty download body")
                    val contentLength = body.contentLength()
                    if (contentLength > maxApkBytes) {
                        throw DownloadSizeLimitException()
                    }
                    val expectedTotal = when {
                        contentLength > 0L -> contentLength
                        release.fileSize > 0L -> release.fileSize
                        else -> 0L
                    }

                    emitDownloadingState(
                        runId = runId,
                        release = release,
                        downloadedBytes = 0L,
                        totalBytes = expectedTotal,
                    )

                    var written = 0L
                    var lastEmitNanos = System.nanoTime()
                    var lastEmittedPercent = if (expectedTotal > 0L) 0 else -1
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (!isCurrentDownloadRun(runId)) {
                                    throw CancellationException("Download cancelled by user")
                                }
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue

                                written += read.toLong()
                                if (written > maxApkBytes) {
                                    throw DownloadSizeLimitException()
                                }
                                output.write(buffer, 0, read)

                                val effectiveTotal = if (expectedTotal > 0L) {
                                    maxOf(expectedTotal, written)
                                } else {
                                    0L
                                }
                                val percent = computeProgressPercent(written, effectiveTotal)
                                val nowNanos = System.nanoTime()
                                val shouldEmit = (nowNanos - lastEmitNanos >= PROGRESS_EMIT_INTERVAL_NANOS) ||
                                    (percent != null && percent == 100 && lastEmittedPercent != 100) ||
                                    (percent != null && percent > lastEmittedPercent && lastEmittedPercent == 0 && written == read.toLong())
                                if (shouldEmit) {
                                    lastEmitNanos = nowNanos
                                    lastEmittedPercent = percent ?: -1
                                    emitDownloadingState(
                                        runId = runId,
                                        release = release,
                                        downloadedBytes = written,
                                        totalBytes = effectiveTotal,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (written <= 0L) {
                        throw IOException("Downloaded APK is empty")
                    }
                    val finalTotal = if (expectedTotal > 0L) maxOf(expectedTotal, written) else written
                    emitDownloadingState(
                        runId = runId,
                        release = release,
                        downloadedBytes = written,
                        totalBytes = finalTotal,
                    )
                    written
                }
            }

            currentCoroutineContext().ensureActive()
            if (!isCurrentDownloadRun(runId)) {
                throw CancellationException("Download cancelled by user")
            }

            updateStateIfCurrentRun(runId) { it.copy(status = AppUpdateStatus.Verifying(release)) }

            val actualSha256 = withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                computeFileSha256Hex(partFile) {
                    context.ensureActive()
                    if (!isCurrentDownloadRun(runId)) throw CancellationException("Verification cancelled by user")
                }
            }
            if (!isCurrentDownloadRun(runId)) {
                throw CancellationException("Download cancelled during verification")
            }
            if (!actualSha256.equals(release.sha256, ignoreCase = true)) {
                deletePartFile(partFile)
                diagnosticLog(
                    LOG_CATEGORY,
                    "sha256_mismatch",
                    "ERROR",
                    "version=${release.versionName}",
                )
                setDownloadError(
                    runId = runId,
                    release = release,
                    message = SHA256_MISMATCH_MESSAGE,
                    retryable = true,
                )
                return
            }

            var readyNotificationTarget: Pair<AppUpdateRelease, Boolean>? = null
            synchronized(downloadLock) {
                if (activeDownloadRunId != runId) return
                val wasPreDownload = activeDownloadIsPreDownload
                val renamed = moveAtomically(partFile, targetFile)
                if (!renamed || !targetFile.isFile) {
                    setDownloadError(runId, release, "安装包保存失败，请检查设备存储空间后重试", retryable = true)
                    return
                }

                val latest = _state.value.discoveredRelease ?: release
                val ready = AppUpdateStatus.ReadyToInstall(release, targetFile.absolutePath)
                val status = reconcileReady(ready, latest)
                if (status is AppUpdateStatus.ReadyToInstall) {
                    val readyJson = if (status.release == latest) preferencesStore.preferences.value.cachedManifestJson
                    else releaseJson
                    recordReadyApk(status, readyJson)
                    cleanupOtherFilesInUpdatesDir(keepFileName = targetFile.name)
                    diagnosticLog(LOG_CATEGORY, "download_verified", "INFO",
                        "version=${release.versionName} bytes=$downloadedBytes")
                    if (wasPreDownload && !hostInForeground) {
                        val mandatory = status.release.minVersionCode > 0L && currentVersionCode < status.release.minVersionCode
                        readyNotificationTarget = status.release to mandatory
                    }
                }
                succeeded = true
                clearActiveDownloadHandles(runId)
                _state.update {
                    it.copy(
                        status = status,
                        newerReleaseHint = newerHint(status, latest),
                        showDialog = it.showDialog && status != AppUpdateStatus.UpToDate,
                    )
                }
            }
            readyNotificationTarget?.let { (readyRelease, mandatory) ->
                runCatching { onPreDownloadReady(readyRelease, mandatory) }
            }
        } catch (ce: CancellationException) {
            deletePartFile(partFile)
            val wasCurrent = isCurrentDownloadRun(runId)
            if (wasCurrent) {
                revertCancelledDownloadForRun(runId, release)
                throw ce
            }
        } catch (exc: DownloadSecurityException) {
            deletePartFile(partFile)
            diagnosticLog(LOG_CATEGORY, "download_insecure_redirect", "WARN", "version=${release.versionName}")
            setDownloadError(runId = runId, release = release, message = exc.message ?: "下载地址不安全，已拦截", retryable = false)
        } catch (_: DownloadSizeLimitException) {
            deletePartFile(partFile)
            diagnosticLog(LOG_CATEGORY, "download_size_exceeded", "WARN", "version=${release.versionName}")
            setDownloadError(runId = runId, release = release, message = SIZE_LIMIT_EXCEEDED_MESSAGE, retryable = false)
        } catch (exc: HttpStatusException) {
            deletePartFile(partFile)
            diagnosticLog(
                LOG_CATEGORY,
                "download_http_error",
                "WARN",
                "version=${release.versionName} code=${exc.statusCode}",
            )
            setDownloadError(
                runId = runId,
                release = release,
                message = "安装包下载失败（HTTP ${exc.statusCode}），请重试",
                retryable = true,
            )
        } catch (exc: Throwable) {
            deletePartFile(partFile)
            if (!isCurrentDownloadRun(runId)) {
                return
            }
            diagnosticLog(
                LOG_CATEGORY,
                "download_failed",
                "WARN",
                "version=${release.versionName} err=${exc.javaClass.simpleName}",
            )
            setDownloadError(
                runId = runId,
                release = release,
                message = "安装包下载中断，请检查网络后重试",
                retryable = true,
            )
        } finally {
            if (!succeeded) {
                deletePartFile(partFile)
            }
            clearActiveDownloadHandles(runId)
        }
    }

    private fun isCurrentDownloadRun(runId: Long): Boolean = synchronized(downloadLock) {
        activeDownloadRunId == runId
    }

    private fun updateStateIfCurrentRun(
        runId: Long,
        transform: (AppUpdateUiState) -> AppUpdateUiState,
    ) = synchronized(downloadLock) {
        if (activeDownloadRunId == runId) _state.update(transform)
    }

    private fun deletePartFile(partFile: File) {
        runCatching { partFile.delete() }
    }

    private fun emitDownloadingState(
        runId: Long,
        release: AppUpdateRelease,
        downloadedBytes: Long,
        totalBytes: Long,
    ) {
        val percent = computeProgressPercent(downloadedBytes, totalBytes)
        updateStateIfCurrentRun(runId) { current ->
            current.copy(
                status = AppUpdateStatus.Downloading(
                    release = release,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes,
                    progressPercent = percent,
                ),
            )
        }
    }

    private fun setDownloadError(
        runId: Long,
        release: AppUpdateRelease,
        message: String,
        retryable: Boolean,
    ) {
        updateStateIfCurrentRun(runId) {
            val latest = it.discoveredRelease ?: release
            val sameAsset = latest.versionCode == release.versionCode && latest.sha256 == release.sha256
            val status = if (sameAsset && evaluate(latest).isUpdateAvailable) {
                AppUpdateStatus.Error(message, retryable, latest)
            } else {
                statusForRelease(latest)
            }
            it.copy(status = status)
        }
    }

    private fun clearActiveDownloadHandles(runId: Long) {
        synchronized(downloadLock) {
            if (activeDownloadRunId == runId) {
                activeDownloadRunId = 0L
                activeDownloadIsPreDownload = false
                activeDownloadCall = null
                activePartFileName = null
                downloadJob = null
            }
        }
    }

    private fun cleanupOtherFilesInUpdatesDir(keepFileName: String) {
        runCatching {
            val dir = updatesDir
            if (!dir.isDirectory) return
            val files = dir.listFiles() ?: return
            for (file in files) {
                if (!file.isFile) continue
                val name = file.name
                if (name == keepFileName) continue
                if (name.endsWith(APK_SUFFIX) || name.endsWith(APK_PART_SUFFIX)) {
                    file.delete()
                }
            }
        }
    }

    private fun resolveInUpdatesDir(fileName: String): File? {
        return try {
            val canonicalRoot = updatesDir.canonicalFile
            if (canonicalRoot.parentFile != cacheDir.canonicalFile) return null
            val candidate = File(canonicalRoot, fileName).canonicalFile
            val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
            if (!candidate.path.startsWith(rootPrefix)) null else candidate
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveExistingInUpdatesDir(fileName: String): File? {
        val target = resolveInUpdatesDir(fileName) ?: return null
        return if (target.isFile && target.length() > 0L) target else null
    }

    private fun computeFileSha256Hex(file: File, checkActive: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                checkActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    digest.update(buffer, 0, read)
                }
            }
        }
        val hash = digest.digest()
        return buildString(hash.size * 2) {
            for (byte in hash) {
                append(String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF))
            }
        }
    }

    private fun moveAtomically(src: File, dest: File): Boolean {
        if (src.renameTo(dest)) return true
        if (dest.exists()) {
            dest.delete()
            if (src.renameTo(dest)) return true
        }
        return try {
            src.inputStream().use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, STREAM_BUFFER_BYTES)
                    output.flush()
                }
            }
            src.delete()
            true
        } catch (_: Throwable) {
            runCatching { dest.delete() }
            false
        }
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }

    private class HttpStatusException(val statusCode: Int) : IOException("HTTP $statusCode")
    private class DownloadSizeLimitException : IOException("APK exceeds max allowed size")
    private class DownloadSecurityException(message: String) : IOException(message)

    companion object {
        const val APK_UPDATES_DIR_NAME: String = "apk_updates"
        const val APK_MIME_TYPE: String = "application/vnd.android.package-archive"
        const val MAX_APK_BYTES: Long = 150L * 1024L * 1024L
        const val UNCONFIGURED_MESSAGE: String =
            "当前构建未配置自动更新源，可前往 GitHub Releases 获取最新版"
        const val SHA256_MISMATCH_MESSAGE: String =
            "安装包校验失败，已拦截安装，请重试"
        const val SIZE_LIMIT_EXCEEDED_MESSAGE: String =
            "安装包体积超过安全上限（150 MB），已拦截下载"

        private const val LOG_CATEGORY: String = "UPDATE"
        private const val APK_SUFFIX: String = ".apk"
        private const val APK_PART_SUFFIX: String = ".apk.part"
        private const val STREAM_BUFFER_BYTES: Int = 16 * 1024
        private const val PROGRESS_EMIT_INTERVAL_NANOS: Long = 120_000_000L
        private const val MANIFEST_CONNECT_TIMEOUT_SEC: Long = 10L
        private const val MANIFEST_READ_TIMEOUT_SEC: Long = 15L
        private const val MANIFEST_CALL_TIMEOUT_SEC: Long = 20L
        private const val DOWNLOAD_CONNECT_TIMEOUT_SEC: Long = 15L
        private const val DOWNLOAD_READ_TIMEOUT_SEC: Long = 30L

        internal fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder().build()

        internal fun normalizeManifestUrl(
            raw: String?,
            allowCleartext: Boolean = false,
        ): String? = AppUpdateManifestParser.validateDownloadUrl(
            raw = raw?.trim().orEmpty(),
            allowCleartext = allowCleartext,
        )

        internal fun sanitizeVersionForFileName(versionName: String): String {
            val cleaned = buildString(versionName.length.coerceAtMost(48)) {
                for (ch in versionName.trim()) {
                    if (length >= 48) break
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_') {
                        append(ch)
                    } else {
                        append('_')
                    }
                }
            }.trim('.', '_', '-')
            return cleaned.ifEmpty { "latest" }
        }

        internal fun computeProgressPercent(downloadedBytes: Long, totalBytes: Long): Int? {
            if (totalBytes <= 0L) return null
            val raw = ((downloadedBytes * 100L) / totalBytes).toInt()
            return raw.coerceIn(0, 100)
        }

        fun createUnknownSourcesSettingsIntent(context: Context): Intent {
            val packageUri = Uri.parse("package:${context.packageName}")
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }

        internal fun defaultCanRequestPackageInstalls(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
            } else {
                true
            }
        }

        private const val MIN_INSTALLER_RESULT_GUARD_MS: Long = 800L
        private const val INSTANT_ABORT_FALLBACK_THRESHOLD_MS: Long = 600L
        private const val MIUI_PACKAGE_INSTALLER_PKG: String = "com.miui.packageinstaller"

        internal fun hasMiuiPackageInstaller(context: Context): Boolean =
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(MIUI_PACKAGE_INSTALLER_PKG, 0) != null
            }.getOrDefault(false)

        /**
         * 小米 `com.miui.packageinstaller`（5.5.4+）在 Android 13（API 33）及以下会直接拦截第三方应用的
         * `PackageInstaller` 会话安装（`blocked session install because sdk version too low`）并瞬间回传
         * `STATUS_FAILURE_ABORTED`；在这些设备上默认直接走 `ACTION_VIEW` + `FileProvider` 系统安装界面。
         */
        internal fun shouldPreferPackageInstallerSession(
            sdkInt: Int = Build.VERSION.SDK_INT,
            manufacturer: String = Build.MANUFACTURER.orEmpty(),
            brand: String = Build.BRAND.orEmpty(),
            hasMiuiPackageInstaller: Boolean = false,
        ): Boolean {
            val isXiaomiFamily = hasMiuiPackageInstaller ||
                manufacturer.equals("Xiaomi", ignoreCase = true) ||
                manufacturer.equals("Redmi", ignoreCase = true) ||
                manufacturer.equals("POCO", ignoreCase = true) ||
                brand.equals("Xiaomi", ignoreCase = true) ||
                brand.equals("Redmi", ignoreCase = true) ||
                brand.equals("POCO", ignoreCase = true)
            if (isXiaomiFamily && sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                return false
            }
            return true
        }

        internal fun buildInstallApkIntent(
            context: Context,
            apkFile: File,
            inSameTask: Boolean,
        ): Intent {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (inSameTask) {
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                } else {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }

        internal fun defaultLaunchApkInstaller(context: Context, apkFile: File) {
            if (context is ApkInstallLauncherHost) {
                context.launchApkInstallerForResult(
                    buildInstallApkIntent(context, apkFile, inSameTask = true),
                )
                return
            }
            val inSameTask = context is Activity
            context.startActivity(buildInstallApkIntent(context, apkFile, inSameTask = inSameTask))
        }
    }
}
