package io.github.oinzc.flamecontractor.core.update

internal class AppUpdateNotificationDispatcher(
    private val preferences: AppUpdatePreferencesStore,
    private val notify: (versionName: String, versionCode: Long, summary: String, isMandatory: Boolean) -> Boolean,
) {
    @Synchronized
    fun onReleaseDiscovered(release: AppUpdateRelease, isMandatory: Boolean, trigger: AppUpdateTrigger) {
        if (trigger == AppUpdateTrigger.MANUAL) return
        val current = preferences.preferences.value
        if (!current.autoCheckEnabled) return
        val code = release.versionCode
        val shouldNotify = if (isMandatory) {
            code > current.lastNotifiedMandatoryVersionCode
        } else {
            code != current.ignoredVersionCode &&
                code > maxOf(current.lastNotifiedVersionCode, current.lastNotifiedMandatoryVersionCode)
        }
        if (shouldNotify && notify(release.versionName, code, release.changelog, isMandatory)) {
            preferences.recordNotifiedVersion(code, isMandatory)
        }
    }
}
