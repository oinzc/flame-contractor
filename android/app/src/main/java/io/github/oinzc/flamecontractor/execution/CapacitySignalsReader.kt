package io.github.oinzc.flamecontractor.execution

import android.app.ActivityManager
import android.content.Context
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry

/**
 * 读取当前进程的 Android 内存与 WebView 多 Profile 能力快照，供
 * `ExecutionForegroundService` 与 `LoginWebViewActivity` 统一向 `ProcessWebViewSlotRegistry` 传入。
 */
object CapacitySignalsReader {

    fun read(context: Context): CapacitySignals {
        val appContext = context.applicationContext ?: context
        val multiProfile = runCatching { WebViewProfileRegistry.isMultiProfileSupported() }
            .getOrDefault(false)
        val activityManager = runCatching {
            appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull()
        if (activityManager == null) {
            return CapacitySignals(multiProfileSupported = multiProfile)
        }
        val memInfo = ActivityManager.MemoryInfo()
        val gotMem = runCatching {
            activityManager.getMemoryInfo(memInfo)
            true
        }.getOrDefault(false)
        val isLowRam = runCatching { activityManager.isLowRamDevice }.getOrDefault(false)
        return CapacitySignals(
            multiProfileSupported = multiProfile,
            isLowRamDevice = isLowRam,
            lowMemory = if (gotMem) memInfo.lowMemory else false,
            availMemBytes = if (gotMem) memInfo.availMem else -1L,
            thresholdBytes = if (gotMem) memInfo.threshold else -1L,
        )
    }
}
