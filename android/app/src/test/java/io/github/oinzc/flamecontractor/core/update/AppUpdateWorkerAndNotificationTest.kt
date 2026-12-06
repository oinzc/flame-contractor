package io.github.oinzc.flamecontractor.core.update

import io.github.oinzc.flamecontractor.core.notify.LocalNotifier
import io.github.oinzc.flamecontractor.ui.shell.MainNavState
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.shell.shouldDismissOnboardingForLaunchIntent
import io.github.oinzc.flamecontractor.ui.setup.OnboardingEntryMode
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdateWorkerAndNotificationTest {
    @Test
    fun `ordinary notification deduplicates and ignored release can still escalate once`() {
        val store = AppUpdatePreferencesStore()
        val sent = mutableListOf<Boolean>()
        val dispatch = AppUpdateNotificationDispatcher(store) { _, _, _, mandatory ->
            sent += mandatory
            true
        }
        val release = AppUpdateManifestParser.parse("""
            {"schemaVersion":1,"platform":"android","versionName":"0.6.1","versionCode":601,
             "sha256":"${"a".repeat(64)}","downloadUrl":"https://example.com/app.apk"}
        """.trimIndent())
        repeat(2) { dispatch.onReleaseDiscovered(release, false, AppUpdateTrigger.BACKGROUND_WORKER) }
        store.setIgnoredVersionCode(601)
        dispatch.onReleaseDiscovered(release, false, AppUpdateTrigger.FOREGROUND_RESUME)
        repeat(2) { dispatch.onReleaseDiscovered(release.copy(minVersionCode = 600), true, AppUpdateTrigger.BACKGROUND_WORKER) }
        assertEquals(listOf(false, true), sent)
        assertEquals(601L, store.preferences.value.lastNotifiedVersionCode)
        assertEquals(601L, store.preferences.value.lastNotifiedMandatoryVersionCode)
    }

    @Test
    fun `update notification routes to update settings`() {
        val nav = MainNavState().applyLaunchIntent(LocalNotifier.CATEGORY_APP_UPDATE, false)
        assertEquals(SettingsSection.UPDATES, nav.activeSettingsSection)
        assertTrue(shouldDismissOnboardingForLaunchIntent(
            showOnboardingWizard = true,
            entryMode = OnboardingEntryMode.FIRST_RUN,
            category = LocalNotifier.CATEGORY_APP_UPDATE,
            hasAccountTarget = false,
            feedbackIssueNumber = null,
        ))
    }
}
