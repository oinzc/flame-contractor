package io.github.oinzc.flamecontractor.core.update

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
}
