package io.github.oinzc.flamecontractor.core.update

internal class AppUpdateNotificationDispatcher(
    private val preferences: AppUpdatePreferencesStore,
    private val notify: (versionName: String, versionCode: Long, summary: String, isMandatory: Boolean) -> Boolean,
    private val notifyReady: (versionName: String, versionCode: Long, isMandatory: Boolean) -> Boolean,
) {
    constructor(
        preferences: AppUpdatePreferencesStore,
        notify: (versionName: String, versionCode: Long, summary: String, isMandatory: Boolean) -> Boolean,
    ) : this(preferences, notify, { _, _, _ -> false })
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

    @Synchronized
    fun onPreDownloadReady(release: AppUpdateRelease, isMandatory: Boolean) {
        val current = preferences.preferences.value
        if (!current.wifiPreDownloadEnabled) return
        val code = release.versionCode
        if (!isMandatory && code == current.ignoredVersionCode) return
        if (code <= current.lastNotifiedReadyVersionCode) return
        if (notifyReady(release.versionName, code, isMandatory)) {
            preferences.recordNotifiedReadyVersion(code)
        }
    }
}
