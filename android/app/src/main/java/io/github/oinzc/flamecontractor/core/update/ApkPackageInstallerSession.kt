package io.github.oinzc.flamecontractor.core.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

sealed interface ApkPackageInstallerOutcome {
    data class SessionCommitted(val sessionId: Int) : ApkPackageInstallerOutcome
    data class SessionUnavailable(val reason: String) : ApkPackageInstallerOutcome
}

internal object ApkPackageInstallerSession {
    fun launch(
        context: Context,
        apkFile: File,
        commitIfSafe: (Int, () -> Unit) -> Unit,
    ): ApkPackageInstallerOutcome {
        var installer: PackageInstaller? = null
        var sessionId: Int? = null
        var callback: PendingIntent? = null
        return try {
            val packageInstaller = context.packageManager.packageInstaller
            installer = packageInstaller
            val size = apkFile.length()
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(size)
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val id = packageInstaller.createSession(params)
            sessionId = id
            val session = packageInstaller.openSession(id)
            try {
                session.openWrite("base.apk", 0L, size).use { output ->
                    apkFile.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val intent = Intent(context, AppUpdateInstallResultReceiver::class.java)
                    .setAction(AppUpdateInstallResultReceiver.ACTION_INSTALL_RESULT)
                    .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pendingIntent = PendingIntent.getBroadcast(context, id, intent, flags)
                callback = pendingIntent
                commitIfSafe(id) { session.commit(pendingIntent.intentSender) }
                ApkPackageInstallerOutcome.SessionCommitted(id)
            } finally {
                runCatching { session.close() }
            }
        } catch (exc: Exception) {
            runCatching { callback?.cancel() }
            sessionId?.let { runCatching { installer?.abandonSession(it) } }
            ApkPackageInstallerOutcome.SessionUnavailable(exc.javaClass.simpleName)
        }
    }
}
