package io.github.oinzc.flamecontractor.core.update

import android.app.Activity
import io.github.oinzc.flamecontractor.execution.ExecutionMutex
import io.github.oinzc.flamecontractor.scheduler.installHandoffRetryAtMillis
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateInstallSafetyTest {
    @Test
    fun `install handoff excludes scoped execution and expires after two minutes`() {
        val token = ExecutionMutex.tryAcquireSession("send", "account-a") ?: error("Expected idle lock")
        try {
            assertFalse(ExecutionMutex.armInstallHandoffIfIdle("install"))
        } finally {
            ExecutionMutex.releaseSession(token)
        }
        try {
            val now = System.currentTimeMillis()
            assertTrue(ExecutionMutex.armInstallHandoffIfIdle("install", nowMs = now))
            assertEquals(120_000L, ExecutionMutex.installHandoffRemainingMs(now))
            assertNull(ExecutionMutex.tryAcquireSession("login", "account-b"))
            assertFalse(ExecutionMutex.tryEnterExecutionDispatch())
            assertEquals(now + 30_000L, installHandoffRetryAtMillis(now, 120_000L))
            assertEquals(now + 10_000L, installHandoffRetryAtMillis(now, 5_000L))
            assertFalse(ExecutionMutex.isInstallHandoffActive(now + 120_000L))
        } finally {
            ExecutionMutex.clearInstallHandoff()
        }
    }

    @Test
    fun `first launch does not show upgrade banner and a real upgrade is handled once`() {
        val cache = Files.createTempDirectory("flame-upgrade-test").toFile()
        val store = AppUpdatePreferencesStore()
        var cancellations = 0
        fun manager(code: Long) = AppUpdateManager(
            preferencesStore = store,
            manifestUrlProvider = { "" },
            currentVersionName = "1.0.$code",
            currentVersionCode = code,
            isDebugVariant = false,
            cacheDir = cache,
            diagnosticLog = { _, _, _, _ -> },
            cancelAppUpdateNotifications = { cancellations++ },
        )
        try {
            manager(1).handleUpgradeCompletedIfNeeded()
            assertNull(store.preferences.value.pendingUpgradeToastVersionName)
            val upgraded = manager(2)
            upgraded.handleUpgradeCompletedIfNeeded()
            assertEquals("1.0.2", upgraded.state.value.postUpgradeBannerVersion)
            assertEquals(1, cancellations)
            upgraded.dismissPostUpgradeBanner()
            upgraded.handleUpgradeCompletedIfNeeded()
            assertNull(store.preferences.value.pendingUpgradeToastVersionName)
            assertEquals(1, cancellations)
        } finally {
            cache.deleteRecursively()
        }
    }
    @Test
    fun `a cold process honors the persisted installation deadline`() {
        val now = System.currentTimeMillis()
        val store = AppUpdatePreferencesStore(AppUpdatePreferences(installHandoffUntilEpochMs = now + 100_000L))
        ExecutionMutex.attachInstallHandoffStore(store)
        try {
            assertEquals(100_000L, ExecutionMutex.installHandoffRemainingMs(now))
            assertNull(ExecutionMutex.tryAcquireGlobalSession("scan"))
            assertTrue(ExecutionMutex.clearInstallHandoff())
            assertEquals(0L, store.preferences.value.installHandoffUntilEpochMs)
        } finally {
            ExecutionMutex.clearInstallHandoff()
            ExecutionMutex.attachInstallHandoffStore(AppUpdatePreferencesStore())
        }
    }

    @Test
    fun `switching back to host onResume keeps install handoff until explicit installer result or upgrade`() {
        val cache = Files.createTempDirectory("flame-resume-handoff").toFile()
        val apkDir = java.io.File(cache, AppUpdateManager.APK_UPDATES_DIR_NAME).apply { mkdirs() }
        val apkBytes = "fake-apk-bytes".toByteArray()
        val apkFile = java.io.File(apkDir, "update-0.9.11.apk").apply { writeBytes(apkBytes) }
        val apkSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(apkBytes)
            .joinToString("") { "%02x".format(it) }
        val store = AppUpdatePreferencesStore()
        var now = 1_700_000_000_000L
        var cancelledReschedules = 0
        var launchCount = 0
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        val dummyContext = android.content.ContextWrapper(null)
        try {
            val manifest = """
                {"schemaVersion":1,"platform":"android","versionName":"0.9.11","versionCode":911,
                 "fileSize":${apkBytes.size},"sha256":"$apkSha",
                 "downloadUrl":"${server.url("/update.apk")}"}
            """.trimIndent()
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(manifest))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(apkBytes)))
            val manager = AppUpdateManager(
                preferencesStore = store,
                manifestUrlProvider = { server.url("/latest.json").toString() },
                currentVersionName = "0.9.10",
                currentVersionCode = 910L,
                isDebugVariant = false,
                cacheDir = cache,
                clockMillis = { now },
                allowCleartextForTests = true,
                canRequestPackageInstalls = { true },
                installerLauncher = { _, _ -> launchCount++ },
                diagnosticLog = { _, _, _, _ -> },
                onInstallHandoffCancelled = { cancelledReschedules++ },
            )
            kotlinx.coroutines.runBlocking {
                manager.checkForUpdates(AppUpdateTrigger.MANUAL)
                manager.startDownload()
                kotlinx.coroutines.withTimeout(5_000L) {
                    while (manager.state.value.status !is AppUpdateStatus.ReadyToInstall) {
                        kotlinx.coroutines.delay(20L)
                    }
                }
                assertEquals(AppUpdateInstallOutcome.Launched, manager.requestSafeInstall(dummyContext))
                assertEquals(1, launchCount)
                assertTrue(ExecutionMutex.isInstallHandoffActive())

                // Plain onResume (user switched back to MainActivity while installer is still open) MUST NOT clear lock
                assertNull(manager.onHostResumed(dummyContext))
                assertTrue(ExecutionMutex.isInstallHandoffActive())
                assertEquals(0, cancelledReschedules)
            }

            // Instant RESULT_CANCELED (< 800ms OEM singleTask quirk) keeps handoff lock active
            now += 200L
            assertFalse(manager.onInstallActivityResult(Activity.RESULT_CANCELED))
            assertTrue(ExecutionMutex.isInstallHandoffActive())
            assertEquals(0, cancelledReschedules)

            // Explicit RESULT_CANCELED after >= 800ms clears handoff lock and triggers reschedule
            now += 1_000L
            assertTrue(manager.onInstallActivityResult(Activity.RESULT_CANCELED))
            assertFalse(ExecutionMutex.isInstallHandoffActive())
            assertEquals(1, cancelledReschedules)
        } finally {
            server.shutdown()
            ExecutionMutex.clearInstallHandoff()
            apkFile.delete()
            cache.deleteRecursively()
        }
    }
}
