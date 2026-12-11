package io.github.oinzc.flamecontractor.core.update

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToLong

/**
 * 应用内更新偏好与节流持久化状态。
 */
data class AppUpdatePreferences(
    val autoCheckEnabled: Boolean = true,
    val lastAutoCheckAtEpochMs: Long = 0L,
    val ignoredVersionCode: Long = 0L,
    val lastKnownLatestVersionName: String? = null,
    val lastKnownLatestVersionCode: Long = 0L,
    val lastSuccessfulCheckAtEpochMs: Long = lastAutoCheckAtEpochMs,
    val nextRetryAfterEpochMs: Long = 0L,
    val lastFailedCheckAtEpochMs: Long = 0L,
    val consecutiveFailureCount: Int = 0,
    val lastNotifiedVersionCode: Long = 0L,
    val lastNotifiedMandatoryVersionCode: Long = 0L,
    val lastNotifiedReadyVersionCode: Long = 0L,
    val lastSeenInstalledVersionCode: Long = 0L,
    val pendingUpgradeToastVersionName: String? = null,
    val installHandoffUntilEpochMs: Long = 0L,
    val cachedManifestEtag: String? = null,
    val cachedManifestJson: String? = null,
    val cachedManifestUrl: String? = null,
    val wifiPreDownloadEnabled: Boolean = false,
    val preDownloadedVersionCode: Long = 0L,
    val preDownloadedSha256: String = "",
    val preDownloadedFilePath: String = "",
    val preDownloadedMinVersionCode: Long = 0L,
    val preDownloadedReleaseJson: String? = null,
    val installSessionId: Int? = null,
)

/**
 * 轻量更新偏好存储：
 * - 生产环境通过 [fromContext] 持久化到 `SharedPreferences("flame_app_update_prefs", Context.MODE_PRIVATE)`；
 * - 支持纯内存直接构造（零 Android 依赖），便于 JVM 单元测试覆盖节流与忽略状态。
 */
class AppUpdatePreferencesStore(
    initialPreferences: AppUpdatePreferences = AppUpdatePreferences(),
    private val onPersist: (AppUpdatePreferences) -> Unit = {},
) {
    private val _preferences = MutableStateFlow(initialPreferences)
    val preferences: StateFlow<AppUpdatePreferences> = _preferences.asStateFlow()

    fun setAutoCheckEnabled(enabled: Boolean) {
        update { it.copy(autoCheckEnabled = enabled) }
    }

    fun setWifiPreDownloadEnabled(enabled: Boolean) {
        update { it.copy(wifiPreDownloadEnabled = enabled) }
    }

    fun recordPreDownloadedApk(
        versionCode: Long,
        sha256: String,
        filePath: String,
        minVersionCode: Long,
        releaseJson: String? = null,
    ) {
        update {
            it.copy(
                preDownloadedVersionCode = versionCode,
                preDownloadedSha256 = sha256,
                preDownloadedFilePath = filePath,
                preDownloadedMinVersionCode = minVersionCode,
                preDownloadedReleaseJson = releaseJson,
            )
        }
    }

    fun clearPreDownloadedApk() = recordPreDownloadedApk(0L, "", "", 0L)

    internal fun setInstallSessionId(sessionId: Int?) {
        update { it.copy(installSessionId = sessionId) }
    }

    fun recordCheckAttempt(epochMs: Long) = recordCheckSuccess(epochMs)

    fun recordCheckSuccess(epochMs: Long) {
        update { it.withSuccessfulCheck(epochMs) }
    }

    internal fun recordManifestCheckSuccess(
        epochMs: Long,
        manifestUrl: String,
        etag: String?,
        rawJson: String,
        release: AppUpdateRelease,
    ) {
        update {
            it.withSuccessfulCheck(epochMs).copy(
                cachedManifestUrl = manifestUrl,
                cachedManifestEtag = etag,
                cachedManifestJson = rawJson,
                lastKnownLatestVersionName = release.versionName,
                lastKnownLatestVersionCode = release.versionCode,
            )
        }
    }

    fun recordCheckFailure(epochMs: Long, retryable: Boolean, jitterRatio: Double = 0.0) {
        val now = epochMs.coerceAtLeast(0L)
        update {
            val count = it.consecutiveFailureCount.coerceIn(0, Int.MAX_VALUE - 1) + 1
            val baseDelay = RETRY_DELAYS_MS[(count - 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
            val jitter = jitterRatio.takeIf(Double::isFinite)?.coerceIn(-0.2, 0.2) ?: 0.0
            val delay = if (retryable) {
                (baseDelay * (1 + jitter)).roundToLong().coerceAtMost(DEFAULT_AUTO_CHECK_INTERVAL_MS)
            } else {
                DEFAULT_AUTO_CHECK_INTERVAL_MS
            }
            it.copy(
                consecutiveFailureCount = count,
                lastFailedCheckAtEpochMs = now,
                nextRetryAfterEpochMs = now.coerceAtMost(Long.MAX_VALUE - delay) + delay,
            )
        }
    }

    private fun AppUpdatePreferences.withSuccessfulCheck(epochMs: Long): AppUpdatePreferences {
        val now = epochMs.coerceAtLeast(0L)
        return copy(
            lastAutoCheckAtEpochMs = now,
            lastSuccessfulCheckAtEpochMs = now,
            lastFailedCheckAtEpochMs = 0L,
            consecutiveFailureCount = 0,
            nextRetryAfterEpochMs = 0L,
        )
    }

    internal fun recordNotifiedVersion(versionCode: Long, isMandatory: Boolean) {
        update {
            if (isMandatory) it.copy(lastNotifiedMandatoryVersionCode = maxOf(it.lastNotifiedMandatoryVersionCode, versionCode))
            else it.copy(lastNotifiedVersionCode = maxOf(it.lastNotifiedVersionCode, versionCode))
        }
    }

    internal fun recordNotifiedReadyVersion(versionCode: Long) {
        val safeCode = versionCode.coerceAtLeast(0L)
        update {
            it.copy(lastNotifiedReadyVersionCode = maxOf(it.lastNotifiedReadyVersionCode, safeCode))
        }
    }

    internal fun recordInstalledVersion(versionCode: Long, upgradeVersionName: String?) {
        update {
            it.copy(
                lastSeenInstalledVersionCode = versionCode,
                pendingUpgradeToastVersionName = upgradeVersionName,
            )
        }
    }

    internal fun clearPendingUpgradeToast() {
        update { it.copy(pendingUpgradeToastVersionName = null) }
    }

    internal fun setInstallHandoffUntil(epochMs: Long) {
        update { it.copy(installHandoffUntilEpochMs = epochMs, installSessionId = null) }
    }

    fun setIgnoredVersionCode(versionCode: Long) {
        val safeCode = versionCode.coerceAtLeast(0L)
        update { it.copy(ignoredVersionCode = safeCode) }
    }

    fun clearIgnoredVersion() {
        update { it.copy(ignoredVersionCode = 0L) }
    }

    fun recordKnownLatestRelease(
        versionName: String?,
        versionCode: Long,
    ) {
        val cleanName = versionName?.trim()?.takeIf { it.isNotEmpty() }
        val safeCode = versionCode.coerceAtLeast(0L)
        update {
            it.copy(
                lastKnownLatestVersionName = cleanName,
                lastKnownLatestVersionCode = safeCode,
            )
        }
    }

    fun shouldRunAutoCheck(
        nowEpochMs: Long,
        minSuccessIntervalMs: Long = DEFAULT_AUTO_CHECK_INTERVAL_MS,
        forWifiPreDownload: Boolean = false,
    ): Boolean {
        val current = _preferences.value
        if (forWifiPreDownload && !current.wifiPreDownloadEnabled) return false
        if (!forWifiPreDownload && !current.autoCheckEnabled) return false
        if (nowEpochMs >= current.lastFailedCheckAtEpochMs &&
            current.nextRetryAfterEpochMs > nowEpochMs &&
            current.nextRetryAfterEpochMs - nowEpochMs <= DEFAULT_AUTO_CHECK_INTERVAL_MS
        ) return false
        val last = current.lastSuccessfulCheckAtEpochMs
        return last <= 0L || nowEpochMs < last || nowEpochMs - last >= minSuccessIntervalMs.coerceAtLeast(0L)
    }

    @Synchronized
    private fun update(transform: (AppUpdatePreferences) -> AppUpdatePreferences) {
        val current = _preferences.value
        val next = transform(current)
        if (next == current) return
        onPersist(next)
        _preferences.value = next
    }

    companion object {
        const val PREFS_NAME: String = "flame_app_update_prefs"
        const val DEFAULT_AUTO_CHECK_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L

        private const val KEY_AUTO_CHECK_ENABLED = "auto_check_enabled"
        private const val KEY_LAST_AUTO_CHECK_AT = "last_auto_check_at_epoch_ms"
        private const val KEY_IGNORED_VERSION_CODE = "ignored_version_code"
        private const val KEY_LAST_KNOWN_VERSION_NAME = "last_known_latest_version_name"
        private const val KEY_LAST_KNOWN_VERSION_CODE = "last_known_latest_version_code"
        private const val KEY_LAST_SUCCESSFUL_CHECK_AT = "last_successful_check_at_epoch_ms"
        private const val KEY_NEXT_RETRY_AFTER = "next_retry_after_epoch_ms"
        private const val KEY_LAST_FAILED_CHECK_AT = "last_failed_check_at_epoch_ms"
        private const val KEY_FAILURE_COUNT = "consecutive_failure_count"
        private const val KEY_LAST_NOTIFIED_CODE = "last_notified_version_code"
        private const val KEY_LAST_NOTIFIED_MANDATORY_CODE = "last_notified_mandatory_version_code"
        private const val KEY_LAST_NOTIFIED_READY_CODE = "last_notified_ready_version_code"
        private const val KEY_LAST_SEEN_INSTALLED_CODE = "last_seen_installed_version_code"
        private const val KEY_PENDING_UPGRADE_NAME = "pending_upgrade_toast_version_name"
        private const val KEY_INSTALL_HANDOFF_UNTIL = "install_handoff_until_epoch_ms"
        private const val KEY_CACHED_MANIFEST_ETAG = "cached_manifest_etag"
        private const val KEY_CACHED_MANIFEST_JSON = "cached_manifest_json"
        private const val KEY_CACHED_MANIFEST_URL = "cached_manifest_url"
        private const val KEY_WIFI_PRE_DOWNLOAD_ENABLED = "wifi_pre_download_enabled"
        private const val KEY_PRE_DOWNLOADED_VERSION_CODE = "pre_downloaded_version_code"
        private const val KEY_PRE_DOWNLOADED_SHA256 = "pre_downloaded_sha256"
        private const val KEY_PRE_DOWNLOADED_FILE_PATH = "pre_downloaded_file_path"
        private const val KEY_PRE_DOWNLOADED_MIN_VERSION_CODE = "pre_downloaded_min_version_code"
        private const val KEY_PRE_DOWNLOADED_RELEASE_JSON = "pre_downloaded_release_json"
        private const val KEY_INSTALL_SESSION_ID = "install_session_id"
        private val RETRY_DELAYS_MS = longArrayOf(15L, 30L, 60L, 120L, 360L).map { it * 60_000L }

        fun fromContext(context: Context): AppUpdatePreferencesStore {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return fromSharedPreferences(prefs)
        }

        fun fromSharedPreferences(prefs: SharedPreferences): AppUpdatePreferencesStore {
            val initial = AppUpdatePreferences(
                autoCheckEnabled = prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, true),
                lastAutoCheckAtEpochMs = prefs.getLong(KEY_LAST_AUTO_CHECK_AT, 0L).coerceAtLeast(0L),
                ignoredVersionCode = prefs.getLong(KEY_IGNORED_VERSION_CODE, 0L).coerceAtLeast(0L),
                lastKnownLatestVersionName = prefs.getString(KEY_LAST_KNOWN_VERSION_NAME, null)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
                lastKnownLatestVersionCode = prefs.getLong(KEY_LAST_KNOWN_VERSION_CODE, 0L).coerceAtLeast(0L),
                lastSuccessfulCheckAtEpochMs = prefs.getLong(KEY_LAST_SUCCESSFUL_CHECK_AT, prefs.getLong(KEY_LAST_AUTO_CHECK_AT, 0L)).coerceAtLeast(0),
                nextRetryAfterEpochMs = prefs.getLong(KEY_NEXT_RETRY_AFTER, 0L).coerceAtLeast(0),
                lastFailedCheckAtEpochMs = prefs.getLong(KEY_LAST_FAILED_CHECK_AT, 0L).coerceAtLeast(0),
                consecutiveFailureCount = prefs.getInt(KEY_FAILURE_COUNT, 0).coerceAtLeast(0),
                lastNotifiedVersionCode = prefs.getLong(KEY_LAST_NOTIFIED_CODE, 0L).coerceAtLeast(0),
                lastNotifiedMandatoryVersionCode = prefs.getLong(KEY_LAST_NOTIFIED_MANDATORY_CODE, 0L).coerceAtLeast(0),
                lastNotifiedReadyVersionCode = prefs.getLong(KEY_LAST_NOTIFIED_READY_CODE, 0L).coerceAtLeast(0),
                lastSeenInstalledVersionCode = prefs.getLong(KEY_LAST_SEEN_INSTALLED_CODE, 0L).coerceAtLeast(0),
                pendingUpgradeToastVersionName = prefs.getString(KEY_PENDING_UPGRADE_NAME, null),
                installHandoffUntilEpochMs = prefs.getLong(KEY_INSTALL_HANDOFF_UNTIL, 0L).coerceAtLeast(0),
                cachedManifestEtag = prefs.getString(KEY_CACHED_MANIFEST_ETAG, null),
                cachedManifestJson = prefs.getString(KEY_CACHED_MANIFEST_JSON, null),
                cachedManifestUrl = prefs.getString(KEY_CACHED_MANIFEST_URL, null),
                wifiPreDownloadEnabled = prefs.getBoolean(KEY_WIFI_PRE_DOWNLOAD_ENABLED, false),
                preDownloadedVersionCode = prefs.getLong(KEY_PRE_DOWNLOADED_VERSION_CODE, 0L),
                preDownloadedSha256 = prefs.getString(KEY_PRE_DOWNLOADED_SHA256, "").orEmpty(),
                preDownloadedFilePath = prefs.getString(KEY_PRE_DOWNLOADED_FILE_PATH, "").orEmpty(),
                preDownloadedMinVersionCode = prefs.getLong(KEY_PRE_DOWNLOADED_MIN_VERSION_CODE, 0L),
                preDownloadedReleaseJson = prefs.getString(KEY_PRE_DOWNLOADED_RELEASE_JSON, null),
                installSessionId = prefs.getInt(KEY_INSTALL_SESSION_ID, -1).takeIf { it >= 0 },
            )
            return AppUpdatePreferencesStore(
                initialPreferences = initial,
                onPersist = { state ->
                    val editor = prefs.edit()
                        .putBoolean(KEY_AUTO_CHECK_ENABLED, state.autoCheckEnabled)
                        .putLong(KEY_LAST_AUTO_CHECK_AT, state.lastAutoCheckAtEpochMs)
                        .putLong(KEY_IGNORED_VERSION_CODE, state.ignoredVersionCode)
                        .putLong(KEY_LAST_KNOWN_VERSION_CODE, state.lastKnownLatestVersionCode)
                        .putString(KEY_LAST_KNOWN_VERSION_NAME, state.lastKnownLatestVersionName)
                        .putLong(KEY_LAST_SUCCESSFUL_CHECK_AT, state.lastSuccessfulCheckAtEpochMs)
                        .putLong(KEY_NEXT_RETRY_AFTER, state.nextRetryAfterEpochMs)
                        .putLong(KEY_LAST_FAILED_CHECK_AT, state.lastFailedCheckAtEpochMs)
                        .putInt(KEY_FAILURE_COUNT, state.consecutiveFailureCount)
                        .putLong(KEY_LAST_NOTIFIED_CODE, state.lastNotifiedVersionCode)
                        .putLong(KEY_LAST_NOTIFIED_MANDATORY_CODE, state.lastNotifiedMandatoryVersionCode)
                        .putLong(KEY_LAST_NOTIFIED_READY_CODE, state.lastNotifiedReadyVersionCode)
                        .putLong(KEY_LAST_SEEN_INSTALLED_CODE, state.lastSeenInstalledVersionCode)
                        .putString(KEY_PENDING_UPGRADE_NAME, state.pendingUpgradeToastVersionName)
                        .putLong(KEY_INSTALL_HANDOFF_UNTIL, state.installHandoffUntilEpochMs)
                        .putString(KEY_CACHED_MANIFEST_ETAG, state.cachedManifestEtag)
                        .putString(KEY_CACHED_MANIFEST_JSON, state.cachedManifestJson)
                        .putString(KEY_CACHED_MANIFEST_URL, state.cachedManifestUrl)
                        .putBoolean(KEY_WIFI_PRE_DOWNLOAD_ENABLED, state.wifiPreDownloadEnabled)
                        .putLong(KEY_PRE_DOWNLOADED_VERSION_CODE, state.preDownloadedVersionCode)
                        .putString(KEY_PRE_DOWNLOADED_SHA256, state.preDownloadedSha256)
                        .putString(KEY_PRE_DOWNLOADED_FILE_PATH, state.preDownloadedFilePath)
                        .putLong(KEY_PRE_DOWNLOADED_MIN_VERSION_CODE, state.preDownloadedMinVersionCode)
                        .putString(KEY_PRE_DOWNLOADED_RELEASE_JSON, state.preDownloadedReleaseJson)
                        .putInt(KEY_INSTALL_SESSION_ID, state.installSessionId ?: -1)
                    if (prefs.getLong(KEY_INSTALL_HANDOFF_UNTIL, 0L) != state.installHandoffUntilEpochMs ||
                        prefs.getInt(KEY_INSTALL_SESSION_ID, -1) != (state.installSessionId ?: -1)
                    ) {
                        check(editor.commit()) { "Unable to persist install handoff" }
                    } else {
                        editor.apply()
                    }
                },
            )
        }
    }
}
