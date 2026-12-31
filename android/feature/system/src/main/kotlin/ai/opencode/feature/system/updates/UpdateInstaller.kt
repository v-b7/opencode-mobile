package ai.opencode.feature.system.updates

import ai.opencode.core.dependencies.dependency
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

/** The system installer's answer for an update session, handed to [UpdateClient]. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        dependency(UpdateClient).onInstallResult(intent)
    }
}

/** Hands a verified APK to the system package installer; Android asks the user to confirm. */
internal object UpdateInstaller {
    private const val SESSION_NAME = "opencode-update.apk"

    fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        ownSessions(installer).forEach { id -> runCatching { installer.abandonSession(id) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite(SESSION_NAME, 0, file.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val intent = Intent(context, UpdateInstallReceiver::class.java)
            val pending = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pending.intentSender)
        }
    }

    private fun ownSessions(installer: PackageInstaller): List<Int> = runCatching {
        if (Build.VERSION.SDK_INT >= 34) {
            installer.mySessions.map { it.sessionId }
        } else {
            @Suppress("DEPRECATION")
            installer.allSessions.map { it.sessionId }
        }
    }.getOrDefault(emptyList())
}
