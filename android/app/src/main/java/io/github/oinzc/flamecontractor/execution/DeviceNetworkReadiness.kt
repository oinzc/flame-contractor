package io.github.oinzc.flamecontractor.execution

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.delay

internal sealed interface NetworkReadinessResult {
    data object Ready : NetworkReadinessResult
    data class Offline(val wifiDisabled: Boolean, val waitedMs: Long) : NetworkReadinessResult
}

internal data class DeviceNetworkSnapshot(val usable: Boolean, val wifiDisabled: Boolean)

internal object DeviceNetworkReadiness {
    suspend fun awaitUsableNetwork(context: Context): NetworkReadinessResult =
        awaitUsableNetwork(probe = { snapshot(context) })

    suspend fun awaitUsableNetwork(
        probe: () -> DeviceNetworkSnapshot,
        wait: suspend (Long) -> Unit = { delay(it) },
    ): NetworkReadinessResult {
        var current = probe()
        if (current.usable) return NetworkReadinessResult.Ready
        var waitedMs = 0L
        while (true) {
            val limit = if (current.wifiDisabled) 1_500L else 6_000L
            if (waitedMs >= limit) return NetworkReadinessResult.Offline(current.wifiDisabled, waitedMs)
            val interval = minOf(400L, limit - waitedMs)
            wait(interval)
            waitedMs += interval
            current = probe()
            if (current.usable) {
                wait(800L)
                waitedMs += 800L
                current = probe()
                if (current.usable) return NetworkReadinessResult.Ready
            }
        }
    }

    @Suppress("DEPRECATION")
    fun snapshot(context: Context): DeviceNetworkSnapshot {
        val app = context.applicationContext ?: context
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val active = connectivity?.let { manager -> manager.activeNetwork?.let(manager::getNetworkCapabilities) }
        val usable = active != null && active.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (Build.VERSION.SDK_INT < 28 || active.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED))
        if (usable) return DeviceNetworkSnapshot(usable = true, wifiDisabled = false)

        val wifiState = try {
            app.getSystemService(WifiManager::class.java)?.wifiState
        } catch (_: SecurityException) {
            null
        }
        val wifiOff = when (wifiState) {
            WifiManager.WIFI_STATE_DISABLED -> true
            WifiManager.WIFI_STATE_ENABLED, WifiManager.WIFI_STATE_ENABLING, WifiManager.WIFI_STATE_DISABLING -> false
            else -> {
                // The current manifest grants ACCESS_NETWORK_STATE. Read the system Wi-Fi toggle when
                // WifiManager cannot expose its state without ACCESS_WIFI_STATE.
                try {
                    Settings.Global.getInt(app.contentResolver, "wifi_on", -1) == 0
                } catch (_: SecurityException) {
                    false
                }
            }
        }
        val hasCellular = active?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
            connectivity?.getNetworkInfo(ConnectivityManager.TYPE_MOBILE)?.isAvailable == true ||
            connectivity?.let { manager ->
                manager.allNetworks.any {
                    manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                }
            } == true
        return DeviceNetworkSnapshot(usable = false, wifiDisabled = wifiOff && !hasCellular)
    }
}
