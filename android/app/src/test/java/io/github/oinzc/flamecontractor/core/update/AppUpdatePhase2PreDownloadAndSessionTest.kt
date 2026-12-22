package io.github.oinzc.flamecontractor.core.update

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdatePhase2PreDownloadAndSessionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val apk = "verified update".toByteArray()
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private lateinit var sharedPrefs: SharedPreferences
    private lateinit var store: AppUpdatePreferencesStore
    private lateinit var cacheDir: File
    private var now = 1_800_000_000_000L
    private var launcherCalls = 0
    private var reschedules = 0
    private var notificationCancellations = 0
    private val context = ContextWrapper(null)

    @Before
    fun setUp() {
        server.start()
        cacheDir = tmp.newFolder()
        sharedPrefs = memoryPreferences()
        store = AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs)
        ExecutionMutex.attachInstallHandoffStore(store)
    }

    @After
    fun tearDown() {
        ExecutionMutex.clearInstallHandoff()
        ExecutionMutex.attachInstallHandoffStore(AppUpdatePreferencesStore())
        server.shutdown()
    }

    @Test
    fun `wifi preference defaults off and round trips through SharedPreferences`() {
        assertFalse(manager().state.value.wifiPreDownloadEnabled)
        assertFalse(store.preferences.value.wifiPreDownloadEnabled)
        manager().setWifiPreDownloadEnabled(true)
        val reopened = AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs)
        assertTrue(reopened.preferences.value.wifiPreDownloadEnabled)
        manager(reopened).setWifiPreDownloadEnabled(false)
        assertFalse(AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs).preferences.value.wifiPreDownloadEnabled)
    }

    @Test
    fun `verified APK survives cleanup and cold notification opens it with zero network calls`() = runBlocking {
        val manager = preDownload()
        val ready = manager.state.value.status as AppUpdateStatus.ReadyToInstall
        val persisted = AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs)
        assertEquals(11L, persisted.preferences.value.preDownloadedVersionCode)
        assertEquals(sha256, persisted.preferences.value.preDownloadedSha256)
        assertEquals(ready.apkFilePath, persisted.preferences.value.preDownloadedFilePath)
        assertEquals(9L, persisted.preferences.value.preDownloadedMinVersionCode)
        val file = File(ready.apkFilePath)
        File(file.parentFile, "stale.apk").writeText("old")
        val cold = manager(persisted)
        assertEquals(ready, cold.state.value.status)
        assertEquals(1, cold.cleanupStaleApks())
        assertTrue(file.isFile)
        assertFalse(cold.state.value.showDialog)
        assertNull(cold.openUpdateFromNotification())
        assertEquals(ready, cold.state.value.status)
        assertTrue(cold.state.value.showDialog)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cache invalidates on minimum version bump rollback and replaced checksum`() = runBlocking {
        val changes = listOf(
            manifest(code = 12, minimum = 12),
            manifest(code = 10, minimum = 9),
            manifest(hash = "a".repeat(64)),
        )
        for (change in changes) {
            val manager = preDownload()
            val file = File(store.preferences.value.preDownloadedFilePath)
            now += AppUpdatePreferencesStore.DEFAULT_AUTO_CHECK_INTERVAL_MS
            server.enqueue(MockResponse().setBody(change))
            manager.checkForUpdates(AppUpdateTrigger.BACKGROUND_WORKER)
            assertFalse(file.exists())
            assertEquals(0L, store.preferences.value.preDownloadedVersionCode)
            assertEquals("", store.preferences.value.preDownloadedSha256)
            assertEquals("", store.preferences.value.preDownloadedFilePath)
            assertEquals(0L, store.preferences.value.preDownloadedMinVersionCode)
            assertFalse(manager.state.value.status is AppUpdateStatus.ReadyToInstall)
        }
    }

    @Test
    fun `newer optional manifest keeps old verified asset across restart until a rollback`() = runBlocking {
        val manager = preDownload()
        val ready = manager.state.value.status as AppUpdateStatus.ReadyToInstall
        now += AppUpdatePreferencesStore.DEFAULT_AUTO_CHECK_INTERVAL_MS
        server.enqueue(MockResponse().setBody(manifest(code = 13, hash = "c".repeat(64))))
        manager.checkForUpdates(AppUpdateTrigger.BACKGROUND_WORKER)
        val cold = manager(AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs))
        assertEquals(ready, cold.state.value.status)
        assertEquals(13L, cold.state.value.newerReleaseHint?.versionCode)
        server.enqueue(MockResponse().setBody(manifest(code = 12, hash = "d".repeat(64))))
        cold.checkForUpdates(AppUpdateTrigger.MANUAL)
        assertFalse(File(ready.apkFilePath).exists())
        assertTrue(cold.state.value.status is AppUpdateStatus.UpdateAvailable)
    }

    @Test
    fun `cold start hashes APK and rejects corrupted content`() = runBlocking {
        preDownload()
        val file = File(store.preferences.value.preDownloadedFilePath)
        file.writeBytes(ByteArray(apk.size))
        val persisted = AppUpdatePreferencesStore.fromSharedPreferences(sharedPrefs)
        val cold = manager(persisted)
        assertTrue(cold.state.value.status is AppUpdateStatus.UpdateAvailable)
        assertEquals("", persisted.preferences.value.preDownloadedFilePath)
        assertFalse(file.exists())
    }

    @Test
    fun `predownload is silent opt-in single flight and skips a ready APK`() = runBlocking {
        val manager = manager()
        assertFalse(manager.preDownloadLatestIfEligible())
        assertEquals(0, server.requestCount)
        manager.setWifiPreDownloadEnabled(true)
        server.enqueue(MockResponse().setBody(manifest()))
        server.enqueue(apkResponse().setBodyDelay(400, TimeUnit.MILLISECONDS))
        val first = async { manager.preDownloadLatestIfEligible() }
        val second = async { manager.preDownloadLatestIfEligible() }
        assertEquals(1, listOf(first.await(), second.await()).count { it })
        assertFalse(manager.state.value.showDialog)
        assertFalse(manager.preDownloadLatestIfEligible())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `wifi download honors ignore but downloads a forced update with automatic checks off`() = runBlocking {
        store.setIgnoredVersionCode(11)
        server.enqueue(MockResponse().setBody(manifest()))
        val manager = manager()
        manager.setWifiPreDownloadEnabled(true)
        assertFalse(manager.preDownloadLatestIfEligible())
        assertEquals(1, server.requestCount)
        manager.setAutoCheckEnabled(false)
        now += AppUpdatePreferencesStore.DEFAULT_AUTO_CHECK_INTERVAL_MS
        server.enqueue(MockResponse().setBody(manifest(minimum = 11)))
        server.enqueue(apkResponse())
        assertTrue(manager.preDownloadLatestIfEligible())
        assertTrue(manager.state.value.isMandatoryUpdate)
        assertFalse(manager.state.value.showDialog)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `manual verified download also records ready APK`() = runBlocking {
        server.enqueue(MockResponse().setBody(manifest()))
        server.enqueue(apkResponse())
        val manager = manager()
        manager.checkForUpdates(AppUpdateTrigger.MANUAL)
        manager.startDownload()
        withTimeout(5_000L) {
            manager.state.first { it.status is AppUpdateStatus.ReadyToInstall }
        }
        assertEquals(sha256, store.preferences.value.preDownloadedSha256)
    }

    @Test
    fun `session is preferred and success clears handoff and cancels notifications`() = runBlocking {
        var committed = 0
        val manager = preDownload { _, _, commit ->
            commit(42) { committed++ }
            ApkPackageInstallerOutcome.SessionCommitted(42)
        }
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        assertEquals(1, committed)
        assertEquals(0, launcherCalls)
        assertTrue(ExecutionMutex.isInstallHandoffActive())
        assertFalse(manager.onInstallActivityResult(Activity.RESULT_OK))
        manager.onPackageInstallerSessionResult(PackageInstaller.STATUS_SUCCESS, null, 42)
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertNull(manager.state.value.installFeedback)
        assertEquals(1, notificationCancellations)
    }

    @Test
    fun `unavailable or throwing session falls back and retains the activity result path`() = runBlocking {
        val ready = preDownload()
        assertTrue(ready.state.value.status is AppUpdateStatus.ReadyToInstall)
        val unavailable = manager(session = { _, _, _ -> ApkPackageInstallerOutcome.SessionUnavailable("OEM") })
        val throwing = manager(session = { _, _, _ -> throw SecurityException("OEM") })
        for (manager in listOf(unavailable, throwing)) {
            assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
            assertTrue(ExecutionMutex.isInstallHandoffActive())
            assertTrue(manager.onInstallActivityResult(Activity.RESULT_OK))
        }
        assertEquals(2, launcherCalls)
        assertEquals(2, reschedules)
    }

    @Test
    fun `aborted is neutral and failure enables fallback without releasing another session`() = runBlocking {
        var session = 42
        val manager = preDownload { _, _, commit ->
            val id = session++
            commit(id) {}
            ApkPackageInstallerOutcome.SessionCommitted(id)
        }
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        manager.onPackageInstallerSessionResult(PackageInstaller.STATUS_FAILURE_ABORTED, "user cancelled", 42)
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertEquals(AppUpdateInstallOutcome.Cancelled, manager.state.value.installFeedback)
        assertEquals(1, reschedules)

        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        manager.onPackageInstallerSessionResult(PackageInstaller.STATUS_FAILURE, "late failure", 42)
        assertTrue(ExecutionMutex.isInstallHandoffActive())
        manager.onPackageInstallerSessionResult(PackageInstaller.STATUS_FAILURE, "installer failed", 43)
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertEquals(2, reschedules)
        assertTrue(manager.state.value.installFeedback is AppUpdateInstallOutcome.Failed)
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        assertEquals(1, launcherCalls)
    }

    @Test
    fun `receiver dispatch launches confirmation and reports missing or failed confirmation as failure`() = runBlocking {
        var launches = 0
        val results = mutableListOf<Pair<Int, String?>>()
        fun dispatch(status: Int, launch: () -> Boolean) =
            dispatchAppUpdateInstallResult(status, "platform message", launch) { code, message ->
                results.add(code to message)
            }
        dispatch(PackageInstaller.STATUS_PENDING_USER_ACTION) { launches++; true }
        assertEquals(1, launches)
        assertTrue(results.isEmpty())
        dispatch(PackageInstaller.STATUS_PENDING_USER_ACTION) { false }
        assertEquals(PackageInstaller.STATUS_FAILURE, results.single().first)
        val manager = preDownload { _, _, commit ->
            commit(42) {}
            ApkPackageInstallerOutcome.SessionCommitted(42)
        }
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        dispatchAppUpdateInstallResult(
            PackageInstaller.STATUS_PENDING_USER_ACTION, null,
            launchConfirmation = { throw SecurityException("blocked") },
        ) { status, message -> manager.onPackageInstallerSessionResult(status, message, 42) }
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertEquals(1, reschedules)
        dispatch(PackageInstaller.STATUS_SUCCESS) { error("Unexpected confirmation") }
        dispatch(PackageInstaller.STATUS_FAILURE_ABORTED) { error("Unexpected confirmation") }
        dispatch(PackageInstaller.STATUS_FAILURE) { error("Unexpected confirmation") }
        assertEquals(
            listOf(
                PackageInstaller.STATUS_SUCCESS to null,
                PackageInstaller.STATUS_FAILURE_ABORTED to "platform message",
                PackageInstaller.STATUS_FAILURE to "platform message",
            ),
            results.drop(1),
        )
    }

    @Test
    fun `execution mutex stays locked past 2m TTL while committed install session remains alive`() = runBlocking {
        var sessionAlive = true
        var abandonedIds = mutableListOf<Int>()
        ExecutionMutex.attachInstallHandoffStore(
            store = store,
            isSessionAlive = { sessionAlive },
            abandonSession = { id -> abandonedIds.add(id) },
        )
        val manager = preDownload { _, _, commit ->
            commit(77) {}
            ApkPackageInstallerOutcome.SessionCommitted(77)
        }
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        val afterTtl = System.currentTimeMillis() + 180_000L
        // Session is still alive past 2m TTL -> abandon is attempted, lock MUST remain active!
        assertTrue(ExecutionMutex.isInstallHandoffActive(afterTtl))
        assertEquals(listOf(77), abandonedIds)

        // Once system confirms session is gone, lock releases cleanly!
        sessionAlive = false
        assertFalse(ExecutionMutex.isInstallHandoffActive(afterTtl))
        assertNull(store.preferences.value.installSessionId)
    }

    @Test
    fun `background pending user action defers launch and resumes once host returns to foreground`() = runBlocking {
        var bgNotifyCalls = 0
        var foregroundLaunches = 0
        val recordingContext = object : ContextWrapper(null) {
            override fun startActivity(intent: Intent?) {
                foregroundLaunches++
            }
        }
        val manager = AppUpdateManager(
            preferencesStore = store,
            manifestUrlProvider = { server.url("/latest.json").toString() },
            currentVersionName = "1.0.10",
            currentVersionCode = 10,
            isDebugVariant = false,
            cacheDir = cacheDir,
            clockMillis = { now },
            allowCleartextForTests = true,
            canRequestPackageInstalls = { true },
            installerLauncher = { _, _ -> launcherCalls++ },
            diagnosticLog = { _, _, _, _ -> },
            onInstallHandoffCancelled = { reschedules++ },
            onInstallConfirmationPendingInBackground = { bgNotifyCalls++ },
            isInstallSessionAlive = { true },
            packageInstallerSessionLauncher = { _, _, commit ->
                commit(88) {}
                ApkPackageInstallerOutcome.SessionCommitted(88)
            },
        )
        manager.setWifiPreDownloadEnabled(true)
        server.enqueue(MockResponse().setBody(manifest()))
        server.enqueue(apkResponse())
        manager.checkForUpdates(AppUpdateTrigger.MANUAL)
        manager.dismissDialog()
        assertTrue(manager.preDownloadLatestIfEligible())

        // Host goes to background right after tapping Install
        manager.setHostForeground(false)
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(recordingContext))

        var bgStartActivityCalled = 0
        val accepted = manager.onPackageInstallerPendingUserAction(
            sessionId = 88,
            confirmationIntent = Intent("android.content.pm.action.CONFIRM_INSTALL"),
        ) {
            bgStartActivityCalled++
        }
        assertTrue(accepted)
        assertEquals(0, bgStartActivityCalled)
        assertEquals(1, bgNotifyCalls)
        assertTrue(manager.state.value.pendingInstallConfirmation)

        // Returning to foreground automatically resumes confirmation ONCE
        assertEquals(AppUpdateInstallOutcome.Launched, manager.onHostResumed(recordingContext))
        assertEquals(1, foregroundLaunches)
        // Second onResume does NOT auto-relaunch loop
        assertNull(manager.onHostResumed(recordingContext))
        assertEquals(1, foregroundLaunches)
    }

    @Test
    fun `cancelling preDownload coroutine atomically reverts status so manual download is never stuck`() = runBlocking {
        val manager = manager()
        manager.setWifiPreDownloadEnabled(true)
        server.enqueue(MockResponse().setBody(manifest()))
        server.enqueue(apkResponse().setBodyDelay(2, TimeUnit.SECONDS))
        val preDownloadJob = launch { manager.preDownloadLatestIfEligible() }
        withTimeout(3_000L) {
            manager.state.first { it.status is AppUpdateStatus.Downloading }
            while (server.requestCount < 2) {
                delay(15L)
            }
        }
        preDownloadJob.cancel()
        withTimeout(2_000L) {
            preDownloadJob.join()
        }
        assertTrue(manager.state.value.status is AppUpdateStatus.UpdateAvailable)

        // Manual download immediately works afterwards (not stuck busy)
        server.enqueue(apkResponse())
        manager.startDownload()
        withTimeout(5_000L) {
            manager.state.first { it.status is AppUpdateStatus.ReadyToInstall }
        }
        Unit
    }

    @Test
    fun `skips package installer session on Xiaomi Android 13 and below while keeping Android 14 and other OEMs`() {
        assertFalse(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 33,
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                hasMiuiPackageInstaller = true,
            ),
        )
        assertFalse(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 33,
                manufacturer = "Redmi",
                brand = "Redmi",
                hasMiuiPackageInstaller = false,
            ),
        )
        assertFalse(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 31,
                manufacturer = "Unknown",
                brand = "Unknown",
                hasMiuiPackageInstaller = true,
            ),
        )
        assertTrue(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 34,
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                hasMiuiPackageInstaller = true,
            ),
        )
        assertTrue(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 35,
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                hasMiuiPackageInstaller = true,
            ),
        )
        assertTrue(
            AppUpdateManager.shouldPreferPackageInstallerSession(
                sdkInt = 33,
                manufacturer = "Google",
                brand = "google",
                hasMiuiPackageInstaller = false,
            ),
        )
    }

    @Test
    fun `instant aborted right after confirmation launch switches to ACTION_VIEW for next retry without surprise relaunch`() = runBlocking {
        var session = 70
        val manager = preDownload { _, _, commit ->
            val id = session++
            commit(id) {}
            ApkPackageInstallerOutcome.SessionCommitted(id)
        }
        manager.setHostForeground(true)
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        assertEquals(0, launcherCalls)

        val confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL")
        var confirmStarted = 0
        assertTrue(manager.onPackageInstallerPendingUserAction(70, confirmIntent) { confirmStarted++ })
        assertEquals(1, confirmStarted)

        // 模拟 OEM InstallStart 在 255ms 内硬拒（未弹框即返回 STATUS_FAILURE_ABORTED）
        now += 255L
        manager.onPackageInstallerSessionResult(
            status = PackageInstaller.STATUS_FAILURE_ABORTED,
            statusMessage = null,
            sessionId = 70,
        )

        // 不在回调内突兀二次拉起安装器，先干净释放预约、提示重试并切换 preferActionView
        assertEquals(0, launcherCalls)
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertTrue(manager.state.value.installFeedback is AppUpdateInstallOutcome.Failed)
        assertEquals(1, reschedules)

        // 用户再次点击「立即安装更新」直接走 ACTION_VIEW，不再重踩被拦截的 Session
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        assertEquals(1, launcherCalls)
        assertTrue(ExecutionMutex.isInstallHandoffActive())
        assertEquals(71, session) // 未再次创建 PackageInstaller session
    }

    @Test
    fun `delayed aborted after confirmation launch stays user cancellation without ACTION_VIEW fallback`() = runBlocking {
        val manager = preDownload { _, _, commit ->
            commit(80) {}
            ApkPackageInstallerOutcome.SessionCommitted(80)
        }
        manager.setHostForeground(true)
        assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(context))
        assertTrue(manager.onPackageInstallerPendingUserAction(80, Intent("android.content.pm.action.CONFIRM_INSTALL")) {})

        // 用户看了 2.5 秒后手动点取消
        now += 2_500L
        manager.onPackageInstallerSessionResult(
            status = PackageInstaller.STATUS_FAILURE_ABORTED,
            statusMessage = "user cancelled",
            sessionId = 80,
        )
        assertEquals(0, launcherCalls)
        assertFalse(ExecutionMutex.isInstallHandoffActive())
        assertEquals(AppUpdateInstallOutcome.Cancelled, manager.state.value.installFeedback)
        assertEquals(1, reschedules)
    }

    private fun manager(
        prefs: AppUpdatePreferencesStore = store,
        session: (android.content.Context, File, (Int, () -> Unit) -> Unit) -> ApkPackageInstallerOutcome =
            { _, _, _ -> ApkPackageInstallerOutcome.SessionUnavailable("test") },
    ) = AppUpdateManager(
        preferencesStore = prefs,
        manifestUrlProvider = { server.url("/latest.json").toString() },
        currentVersionName = "1.0.10",
        currentVersionCode = 10,
        isDebugVariant = false,
        cacheDir = cacheDir,
        clockMillis = { now },
        allowCleartextForTests = true,
        canRequestPackageInstalls = { true },
        installerLauncher = { _, _ -> launcherCalls++ },
        diagnosticLog = { _, _, _, _ -> },
        onInstallHandoffCancelled = { reschedules++ },
        cancelAppUpdateNotifications = { notificationCancellations++ },
        packageInstallerSessionLauncher = session,
    )

    private suspend fun preDownload(
        session: (android.content.Context, File, (Int, () -> Unit) -> Unit) -> ApkPackageInstallerOutcome =
            { _, _, _ -> ApkPackageInstallerOutcome.SessionUnavailable("test") },
    ): AppUpdateManager {
        val manager = manager(session = session)
        manager.setWifiPreDownloadEnabled(true)
        server.enqueue(MockResponse().setBody(manifest()))
        server.enqueue(apkResponse())
        // Explicit discovery also exercises the scheduling entry point in production.
        manager.checkForUpdates(AppUpdateTrigger.MANUAL)
        manager.dismissDialog()
        assertTrue(manager.preDownloadLatestIfEligible())
        return manager
    }

    private fun manifest(code: Int = 11, minimum: Int = 9, hash: String = sha256) = """
        {"schemaVersion":1,"platform":"android","versionName":"1.0.$code","versionCode":$code,
         "minVersionCode":$minimum,"fileSize":${apk.size},"sha256":"$hash",
         "downloadUrl":"${server.url("/app.apk")}"}
    """.trimIndent()

    private fun apkResponse() = MockResponse().setBody(Buffer().write(apk))

    private fun memoryPreferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        val editor = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "apply" -> null
                "commit" -> true
                "putString", "putBoolean", "putLong", "putInt" -> {
                    values[args[0] as String] = args[1]
                    proxy
                }
                else -> error("Unexpected editor method ${method.name}")
            }
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "getString", "getBoolean", "getInt", "getLong" -> values.getOrDefault(args[0] as String, args[1])
                else -> error("Unexpected preference method ${method.name}")
            }
        } as SharedPreferences
    }
}
