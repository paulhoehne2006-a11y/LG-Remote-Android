package com.modernlghub.remote.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.modernlghub.remote.R
import com.modernlghub.remote.data.HubApi
import com.modernlghub.remote.data.HubPaths
import com.modernlghub.remote.data.TvAction
import com.modernlghub.remote.data.TvRepository
import com.modernlghub.remote.data.TvState
import com.modernlghub.remote.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * 4×1 media bar for the TV: state on the left, then leiser, stumm, lauter, play/pause, ein/aus.
 * Taps go to the non-exported [MediaWidgetReceiver].
 */
class MediaWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val repo = TvRepository.get(context)
        render(context, manager, ids, repo.state.value)
        val pending = goAsync()
        scope.launch {
            try {
                if (repo.lan.awaitSettled()) withTimeoutOrNull(8_000) { repo.refresh() }
                render(context, manager, ids, repo.state.value)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        private fun ids(context: Context): IntArray = runCatching {
            AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, MediaWidgetProvider::class.java))
        }.getOrNull() ?: IntArray(0)

        fun hasWidgets(context: Context) = ids(context).isNotEmpty()

        /** Re-draw from the current state (no network). */
        fun refreshAll(context: Context) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val manager = AppWidgetManager.getInstance(context) ?: return
            render(context, manager, ids, TvRepository.get(context).state.value)
        }

        /** Second line: what runs and the volume; also decides whether a re-render is needed. */
        internal fun subLine(state: TvState): String {
            val base = TvRemoteWidgetProvider.statusLine(state)
            if (!state.isOnline || state.status.isStandby) return base
            val audio = state.status.audio
            val vol = if (audio.muted) "stumm" else "Lautstärke ${audio.volume}"
            return "$vol · $base"
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, state: TvState) {
            val views = RemoteViews(context.packageName, R.layout.widget_media_4x1)
            views.setImageViewResource(R.id.media_dot, if (state.isOn) R.drawable.widget_dot_on else R.drawable.widget_dot_off)
            views.setTextViewText(R.id.media_sub, subLine(state))
            views.setOnClickPendingIntent(
                R.id.media_info,
                PendingIntent.getActivity(
                    context, REQUEST_OPEN_APP, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            BUTTONS.forEachIndexed { i, (viewId, key) ->
                views.setOnClickPendingIntent(
                    viewId,
                    // One request code per button: intents differing only in extras would be merged.
                    PendingIntent.getBroadcast(
                        context, REQUEST_BUTTON + i,
                        Intent(context, MediaWidgetReceiver::class.java)
                            .setAction(MediaWidgetReceiver.ACTION_PRESS)
                            .putExtra(MediaWidgetReceiver.EXTRA_KEY, key)
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
            manager.updateAppWidget(ids, views)
        }

        private val BUTTONS = listOf(
            R.id.media_vol_down to MediaWidgetReceiver.KEY_VOL_DOWN,
            R.id.media_mute to TvAction.MUTE.key,
            R.id.media_vol_up to MediaWidgetReceiver.KEY_VOL_UP,
            R.id.media_play to TvAction.PLAY_PAUSE.key,
            R.id.media_power to TvAction.POWER.key,
        )

        private const val REQUEST_OPEN_APP = 700
        private const val REQUEST_BUTTON = 710
    }
}

/** Button presses of [MediaWidgetProvider]. Not exported. */
class MediaWidgetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PRESS) return
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val repo = TvRepository.get(context)
        val volumeKey = when (key) {
            KEY_VOL_UP -> "VOLUMEUP"
            KEY_VOL_DOWN -> "VOLUMEDOWN"
            else -> null
        }
        val action = if (volumeKey == null) TvAction.fromExternal(key) ?: return else null
        // Toggles fired twice would undo themselves; volume steps are meant to repeat.
        if (action != null && !Debounce.accept("media_$key")) return
        val pending = goAsync()
        MediaWidgetProvider.scope.launch {
            try {
                withTimeoutOrNull(9_000) {
                    if (volumeKey != null) {
                        repo.lan.awaitSettled()
                        repo.api.post(HubPaths.REMOTE_KEY, JSONObject().put("key", volumeKey).put("fast", true), HubApi.TIMEOUT_KEY)
                        repo.refresh()
                    } else if (action != null) {
                        repo.perform(action)
                    }
                }
            } finally {
                MediaWidgetProvider.refreshAll(context)
                TvRemoteWidgetProvider.refreshAll(context, fetch = false)
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_PRESS = "com.modernlghub.remote.action.MEDIA_PRESS"
        const val EXTRA_KEY = "key"
        const val KEY_VOL_UP = "volume_up"
        const val KEY_VOL_DOWN = "volume_down"
    }
}
