package ai.opencode.feature.system.updates

import ai.opencode.core.sharing.shared
import ai.opencode.feature.system.R
import ai.opencode.feature.system.notifications.SystemNotificationChannels
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat

/** One system notification per new version, when Settings → Updates allows it. */
internal object UpdateNotifications {
    private const val NOTIFICATION_ID = 7301

    fun notifyIfNeeded(context: Context, release: UpdateRelease, ready: Boolean) {
        if (!shared(UpdateKeys.notify).value) return
        val notified = shared(UpdateKeys.notifiedVersion)
        if (notified.value == release.version) return
        notified.set(release.version)

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        SystemNotificationChannels.ensure(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notes = release.notes.ifBlank { context.getString(R.string.system_updates_notification_text) }.take(500)
        val notification = NotificationCompat.Builder(context, SystemNotificationChannels.APP_UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.system_updates_notification_title, release.version))
            .setContentText(context.getString(if (ready) R.string.system_updates_notification_ready else R.string.system_updates_notification_tap))
            .setStyle(NotificationCompat.BigTextStyle().bigText(notes))
            .setAutoCancel(true)
            .setContentIntent(launch)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }
}
