package com.modernlghub.remote.system

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.modernlghub.remote.data.TvRepository
import kotlinx.coroutines.launch

/**
 * Handles the "Erledigt" action on Echo Show reminder notifications.
 * Not exported: only our own PendingIntents reach it.
 */
class ReminderActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_MARK_DONE) return
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(
            EXTRA_NOTIFICATION_ID,
            if (reminderId.isNotEmpty()) ReminderNotifier.notificationIdFor(reminderId) else -1,
        )

        val appContext = context.applicationContext
        if (notificationId >= 0) {
            runCatching {
                appContext.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
            }
        }

        if (reminderId.isEmpty()) return
        val repo = TvRepository.get(appContext)
        if (repo.prefs.echoHubUrl.isBlank()) return

        val pending = goAsync()
        repo.scope.launch {
            try {
                repo.echoClient.ackReminders(listOf(reminderId))
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_DONE = "com.modernlghub.remote.action.REMINDER_DONE"
        const val EXTRA_REMINDER_ID = "reminder_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
