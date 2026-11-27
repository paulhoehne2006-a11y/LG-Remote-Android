package com.modernlghub.remote.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.modernlghub.remote.R
import com.modernlghub.remote.data.SmartDevice
import com.modernlghub.remote.data.SmartHomeCache
import com.modernlghub.remote.data.TvRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Smart-home widget: every lamp and plug from the hub as a tile; a tap switches it.
 *
 * Draws from the cached device list ([com.modernlghub.remote.data.TvPreferences.smartHomeCache])
 * first, then asks the hub. Taps go to the non-exported [SmartHomeWidgetReceiver]; this provider
 * is exported for the system and does not act on click broadcasts itself.
 */
class SmartHomeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
        val pending = goAsync()
        scope.launch {
            try {
                fetch(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Devices being switched right now (shown as "…"). */
        internal val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile
        internal var lastError: String? = null

        private fun ids(context: Context): IntArray = runCatching {
            AppWidgetManager.getInstance(context)
                ?.getAppWidgetIds(ComponentName(context, SmartHomeWidgetProvider::class.java))
        }.getOrNull() ?: IntArray(0)

        /** Re-draw every placed widget from the cache (after a switch or a new device list). */
        fun notifyChanged(context: Context) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val manager = AppWidgetManager.getInstance(context) ?: return
            render(context, manager, ids)
        }

        /** Asks the hub for the current list (only on the home network; otherwise it would time out). */
        internal suspend fun fetch(context: Context) {
            val repo = TvRepository.get(context)
            val list = if (repo.lan.awaitSettled()) withTimeoutOrNull(9_000) { repo.smartDevices() } else null
            lastError = when {
                list != null -> null
                !repo.lanAvailable.value -> "nicht im WLAN"
                else -> "Hub antwortet nicht"
            }
            notifyChanged(context)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val devices = SmartHomeCache.devices(TvRepository.get(context).prefs.smartHomeCache)
            val on = devices.count { it.isOn && it.online }
            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_smarthome)
                views.setTextViewText(
                    R.id.sh_sub,
                    lastError ?: when {
                        devices.isEmpty() -> ""
                        on == 0 -> "alles aus"
                        else -> "$on an"
                    },
                )
                // One adapter per widget id; the data Uri keeps the intents apart.
                val adapter = Intent(context, SmartHomeWidgetService::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                adapter.data = Uri.parse(adapter.toUri(Intent.URI_INTENT_SCHEME))
                @Suppress("DEPRECATION")
                views.setRemoteAdapter(R.id.sh_grid, adapter)
                views.setEmptyView(R.id.sh_grid, R.id.sh_empty)
                views.setPendingIntentTemplate(
                    R.id.sh_grid,
                    PendingIntent.getBroadcast(
                        context, REQUEST_TOGGLE,
                        Intent(context, SmartHomeWidgetReceiver::class.java).setAction(SmartHomeWidgetReceiver.ACTION_TOGGLE),
                        // Mutable: each tile fills in its device id. Explicit component, so that is safe.
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    ),
                )
                views.setOnClickPendingIntent(
                    R.id.sh_refresh,
                    PendingIntent.getBroadcast(
                        context, REQUEST_REFRESH,
                        Intent(context, SmartHomeWidgetReceiver::class.java).setAction(SmartHomeWidgetReceiver.ACTION_REFRESH),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                manager.updateAppWidget(id, views)
            }
            @Suppress("DEPRECATION")
            manager.notifyAppWidgetViewDataChanged(ids, R.id.sh_grid)
        }

        private const val REQUEST_TOGGLE = 600
        private const val REQUEST_REFRESH = 601
    }
}

/** Tile taps and the refresh button of [SmartHomeWidgetProvider]. Not exported. */
class SmartHomeWidgetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TOGGLE -> toggle(context, intent.getStringExtra(EXTRA_DEVICE) ?: return)
            ACTION_REFRESH -> {
                val pending = goAsync()
                SmartHomeWidgetProvider.scope.launch {
                    try {
                        SmartHomeWidgetProvider.fetch(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun toggle(context: Context, id: String) {
        if (!SmartHomeWidgetProvider.busy.add(id)) return   // a second tap while switching would undo it
        SmartHomeWidgetProvider.notifyChanged(context)
        val repo = TvRepository.get(context)
        val pending = goAsync()
        SmartHomeWidgetProvider.scope.launch {
            try {
                val result = withTimeoutOrNull(9_000) { repo.toggleDevice(id) }
                SmartHomeWidgetProvider.lastError = if (result == null) "Schalten fehlgeschlagen" else null
            } finally {
                SmartHomeWidgetProvider.busy.remove(id)
                SmartHomeWidgetProvider.notifyChanged(context)
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.modernlghub.remote.action.SMARTHOME_TOGGLE"
        const val ACTION_REFRESH = "com.modernlghub.remote.action.SMARTHOME_REFRESH"
        const val EXTRA_DEVICE = "device_id"
    }
}

/** Feeds the widget's grid from the cached device list. */
class SmartHomeWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
        private var devices: List<SmartDevice> = emptyList()

        override fun onCreate() = Unit
        override fun onDestroy() = Unit

        override fun onDataSetChanged() {
            devices = SmartHomeCache.devices(TvRepository.get(context).prefs.smartHomeCache)
        }

        override fun getCount() = devices.size
        override fun getViewTypeCount() = 1
        override fun hasStableIds() = true
        override fun getItemId(position: Int) = devices.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
        override fun getLoadingView(): RemoteViews? = null

        override fun getViewAt(position: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_smarthome_item)
            val d = devices.getOrNull(position) ?: return views
            val busy = d.id in SmartHomeWidgetProvider.busy
            val tile = WidgetTile.of(d, busy)
            views.setTextViewText(R.id.item_name, d.name)
            views.setTextViewText(R.id.item_state, tile.stateText)
            views.setInt(R.id.item_root, "setBackgroundResource", if (tile.on) R.drawable.widget_device_bg_on else R.drawable.widget_device_bg)
            views.setInt(R.id.item_circle, "setColorFilter", tile.circleColor)
            views.setImageViewResource(R.id.item_icon, if (d.isPlug) R.drawable.ic_plug else R.drawable.ic_bulb)
            views.setInt(R.id.item_icon, "setColorFilter", tile.iconColor)
            views.setFloat(R.id.item_root, "setAlpha", if (d.online) 1f else 0.45f)
            views.setContentDescription(R.id.item_root, "${d.name}${if (d.room.isNotBlank()) ", ${d.room}" else ""}: ${tile.stateText}")
            if (d.online) {
                views.setOnClickFillInIntent(R.id.item_root, Intent().putExtra(SmartHomeWidgetReceiver.EXTRA_DEVICE, d.id))
            }
            return views
        }
    }
}

/** Colours and text of one widget tile (pure, so it can be unit-tested). */
internal data class WidgetTile(val on: Boolean, val stateText: String, val circleColor: Int, val iconColor: Int) {
    companion object {
        private const val SURFACE = 0xFF2A2A30.toInt()
        private const val AMBER = 0xFFFBBF24.toInt()
        private const val GREY = 0xFFA6A6AE.toInt()

        fun of(d: SmartDevice, busy: Boolean): WidgetTile {
            val on = d.isOn && d.online
            val tone = if (!d.isPlug) d.rgb?.let { 0xFF000000.toInt() or it } ?: AMBER else AMBER
            val text = when {
                busy -> "…"
                !d.online -> "Offline"
                on && d.canDim && d.brightness != null -> "An · ${d.brightness} %"
                on -> "An"
                else -> "Aus"
            }
            val icon = if (!on) GREY else if (luminance(tone) > 0.35) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            return WidgetTile(on, text, if (on) tone else SURFACE, icon)
        }

        /** Relative luminance (sRGB) of an ARGB colour, 0..1. */
        fun luminance(argb: Int): Double {
            fun ch(v: Int): Double {
                val c = v / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * ch(argb shr 16 and 0xFF) + 0.7152 * ch(argb shr 8 and 0xFF) + 0.0722 * ch(argb and 0xFF)
        }
    }
}
