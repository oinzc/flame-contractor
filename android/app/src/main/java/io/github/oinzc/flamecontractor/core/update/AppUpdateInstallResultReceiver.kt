package io.github.oinzc.flamecontractor.core.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import io.github.oinzc.flamecontractor.app.FlameApplication

class AppUpdateInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
        val app = context.applicationContext as? FlameApplication ?: return
        val manager = app.container.appUpdateManager
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sessionId < 0) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        dispatchAppUpdateInstallResult(
            status = status,
            statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            launchConfirmation = {
                val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                manager.onPackageInstallerPendingUserAction(
                    sessionId = sessionId,
                    confirmationIntent = confirmation,
                ) { targetIntent ->
                    context.startActivity(targetIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            onResult = { result, message ->
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
                }
                manager.onPackageInstallerSessionResult(result, message, sessionId)
            },
        )
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "io.github.oinzc.flamecontractor.action.APP_UPDATE_INSTALL_RESULT"
    }
}

internal fun dispatchAppUpdateInstallResult(
    status: Int,
    statusMessage: String?,
    launchConfirmation: () -> Boolean,
    onResult: (Int, String?) -> Unit,
) {
    when (status) {
        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
            val launched = try {
                launchConfirmation()
            } catch (exc: Exception) {
                onResult(PackageInstaller.STATUS_FAILURE, "Confirmation launch failed (${exc.javaClass.simpleName})")
                return
            }
            if (!launched) onResult(PackageInstaller.STATUS_FAILURE, "Install confirmation unavailable")
        }
        PackageInstaller.STATUS_SUCCESS -> onResult(status, null)
        else -> onResult(status, statusMessage)
    }
}
