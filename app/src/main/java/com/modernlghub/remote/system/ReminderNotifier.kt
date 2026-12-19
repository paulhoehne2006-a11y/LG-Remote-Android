package com.modernlghub.remote.system

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.modernlghub.remote.ModernLgApplication
import com.modernlghub.remote.R
import com.modernlghub.remote.data.EchoReminder
import com.modernlghub.remote.ui.MainActivity

/** Posts high-priority Android notifications for incoming Echo Show reminders. */
object ReminderNotifier {

    /**
     * Derives a stable, positive notification ID from the reminder ID, avoiding
     * collision with [TvPresenceService]'s foreground notification ID (1001).
     */
    fun notificationIdFor(reminderId: String): Int {
        val positive = reminderId.hashCode() and 0x7FFFFFFF
        return if (positive in 1000..1010) positive + 100 else positive
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Shows the notification if `POST_NOTIFICATIONS` is granted; returns true if posted. */
    fun show(context: Context, reminder: EchoReminder): Boolean {
        if (!canPost(context)) return false
        val appContext = context.applicationContext
        val notifId = notificationIdFor(reminder.id)
        val title = reminder.title.ifBlank { appContext.getString(R.string.reminder_channel_name) }
        val details = reminder.details

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val doneIntent = Intent(appContext, ReminderActionReceiver::class.java).apply {
            action = ReminderActionReceiver.ACTION_MARK_DONE
            putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, reminder.id)
            putExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
        }
        val donePi = PendingIntent.getBroadcast(
            appContext,
            notifId,
            doneIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(appContext, ModernLgApplication.CHANNEL_ID_REMINDERS)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(
                R.drawable.ic_reminder,
                appContext.getString(R.string.reminder_action_done),
                donePi,
            )

        if (details.isNotBlank()) {
            builder.setContentText(details)
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(details))
        }
        if (reminder.createdAt > 0L) {
            builder.setWhen(reminder.createdAt)
            builder.setShowWhen(true)
        }

        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            manager.notify(notifId, builder.build())
            true
        }.getOrDefault(false)
    }
}
