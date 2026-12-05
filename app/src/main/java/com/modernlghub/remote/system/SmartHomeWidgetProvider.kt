package com.modernlghub.remote.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.modernlghub.remote.R
import com.modernlghub.remote.data.SmartDevice
import com.modernlghub.remote.data.SmartHomeCache
import com.modernlghub.remote.data.TvRepository
import com.modernlghub.remote.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The smart-home widgets. All of them draw from the cached device list
 * ([com.modernlghub.remote.data.TvPreferences.smartHomeCache]) first and then ask the hub.
 * Taps go to the non-exported [SmartHomeWidgetReceiver]; the providers are exported for the
 * system and do not act on click broadcasts themselves.
 *
 *  - [SmartHomeWidgetProvider]  2×2 grid: the favourites from the settings, or every device
 *  - [RoomWidgetProvider]       2×2 grid of one room plus an "alle an/aus" button
 *  - [DeviceWidgetProvider]     1×1 tile for one lamp or plug
 */
class SmartHomeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        SmartHomeWidgets.updateAndFetch(context, this)

    companion object {
        /** Re-draw every smart-home widget from the cache (after a switch or a new device list). */
        fun notifyChanged(context: Context) = SmartHomeWidgets.renderAll(context)
    }
}

class RoomWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        SmartHomeWidgets.updateAndFetch(context, this)

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = WidgetPrefs(context)
        ids.forEach(prefs::forget)
    }
}

class DeviceWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        SmartHomeWidgets.updateAndFetch(context, this)

    override fun onDeleted(context: Context, ids: IntArray) {
        val prefs = WidgetPrefs(context)
        ids.forEach(prefs::forget)
    }
}

internal object SmartHomeWidgets {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Devices being switched right now (shown as "…"). */
    val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    var lastError: String? = null

    private const val REQUEST_TOGGLE = 600
    private const val REQUEST_REFRESH = 601
    private const val REQUEST_OPEN_APP = 602
    private const val REQUEST_ROOM_ALL = 10_000
    private const val REQUEST_DEVICE = 20_000

    const val EXTRA_ROOM = "filter_room"
    const val EXTRA_FAVORITES = "filter_favorites"

    private fun ids(context: Context, provider: Class<*>): IntArray = runCatching {
        AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, provider))
    }.getOrNull() ?: IntArray(0)

    fun anyPlaced(context: Context) = listOf(SmartHomeWidgetProvider::class.java, RoomWidgetProvider::class.java, DeviceWidgetProvider::class.java)
        .any { ids(context, it).isNotEmpty() }

    /** onUpdate: draw now from the cache, then fetch from the hub under goAsync(). */
    fun updateAndFetch(context: Context, receiver: BroadcastReceiver) {
        renderAll(context)
        val pending = receiver.goAsync()
        scope.launch {
            try {
                fetch(context)
            } finally {
                pending.finish()
            }
        }
    }

    /** Asks the hub for the current list (only on the home network; otherwise it would time out). */
    suspend fun fetch(context: Context) {
        val repo = TvRepository.get(context)
        val list = if (repo.lan.awaitSettled()) withTimeoutOrNull(9_000) { repo.smartDevices() } else null
        lastError = when {
            list != null -> null
            !repo.lanAvailable.value -> "nicht im WLAN"
            else -> "Hub antwortet nicht"
        }
        renderAll(context)
    }

    fun cached(context: Context): List<SmartDevice> =
        SmartHomeCache.devices(TvRepository.get(context).prefs.smartHomeCache)

    fun renderAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val devices = cached(context)
        val prefs = WidgetPrefs(context)
        val grids = ids(context, SmartHomeWidgetProvider::class.java)
        val rooms = ids(context, RoomWidgetProvider::class.java)
        grids.forEach { renderGrid(context, manager, it, room = null, WidgetPrefs.applyFavorites(devices, prefs.favorites)) }
        rooms.forEach { id ->
            val room = prefs.room(id) ?: return@forEach   // not configured yet
            renderGrid(context, manager, id, room, devices.filter { WidgetPrefs.roomName(it) == room })
        }
        val gridIds = grids + rooms
        @Suppress("DEPRECATION")
        if (gridIds.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(gridIds, R.id.sh_grid)
        ids(context, DeviceWidgetProvider::class.java).forEach { id ->
            renderDevice(context, manager, id, prefs.device(id)?.let { want -> devices.firstOrNull { it.id == want } }, prefs.device(id) != null)
        }
    }

    private fun summary(shown: List<SmartDevice>): String {
        lastError?.let { return it }
        if (shown.isEmpty()) return ""
        val on = shown.count { it.isOn && it.online }
        return if (on == 0) "alles aus" else "$on an"
    }

    private fun renderGrid(context: Context, manager: AppWidgetManager, id: Int, room: String?, shown: List<SmartDevice>) {
        val views = RemoteViews(context.packageName, R.layout.widget_smarthome)
        views.setTextViewText(R.id.sh_title, room ?: context.getString(R.string.smarthome_widget_title))
        views.setTextViewText(R.id.sh_sub, summary(shown))
        // One adapter per widget id; the data Uri keeps the intents apart.
        val adapter = Intent(context, SmartHomeWidgetService::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .apply { if (room != null) putExtra(EXTRA_ROOM, room) else putExtra(EXTRA_FAVORITES, true) }
        adapter.data = Uri.parse(adapter.toUri(Intent.URI_INTENT_SCHEME))
        @Suppress("DEPRECATION")
        views.setRemoteAdapter(R.id.sh_grid, adapter)
        views.setEmptyView(R.id.sh_grid, R.id.sh_empty)
        views.setPendingIntentTemplate(
            R.id.sh_grid,
            PendingIntent.getBroadcast(
                context, REQUEST_TOGGLE,
                receiverIntent(context, SmartHomeWidgetReceiver.ACTION_TOGGLE),
                // Mutable: each tile fills in its device id. Explicit component, so that is safe.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            ),
        )
        views.setOnClickPendingIntent(
            R.id.sh_refresh,
            PendingIntent.getBroadcast(
                context, REQUEST_REFRESH, receiverIntent(context, SmartHomeWidgetReceiver.ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        views.setOnClickPendingIntent(R.id.sh_title, openApp(context))
        if (room != null) {
            val anyOn = shown.any { it.isOn && it.online }
            views.setViewVisibility(R.id.sh_all, View.VISIBLE)
            views.setInt(R.id.sh_all, "setColorFilter", if (anyOn) 0xFFFBBF24.toInt() else 0xFFA6A6AE.toInt())
            views.setContentDescription(R.id.sh_all, if (anyOn) "Alles in $room aus" else "Alles in $room an")
            views.setOnClickPendingIntent(
                R.id.sh_all,
                PendingIntent.getBroadcast(
                    context, REQUEST_ROOM_ALL + id,
                    receiverIntent(context, SmartHomeWidgetReceiver.ACTION_ROOM)
                        .putExtra(SmartHomeWidgetReceiver.EXTRA_ROOM, room)
                        .putExtra(SmartHomeWidgetReceiver.EXTRA_ON, !anyOn),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        } else {
            views.setViewVisibility(R.id.sh_all, View.GONE)
        }
        manager.updateAppWidget(id, views)
    }

    private fun renderDevice(context: Context, manager: AppWidgetManager, id: Int, device: SmartDevice?, configured: Boolean) {
        val views = RemoteViews(context.packageName, R.layout.widget_device_1x1)
        if (device == null) {
            views.setTextViewText(R.id.dev_name, if (configured) "Gerät fehlt" else "…")
            views.setTextViewText(R.id.dev_state, if (configured) "In der App aktualisieren" else "")
            views.setInt(R.id.dev_circle, "setColorFilter", 0xFF2A2A30.toInt())
            views.setInt(R.id.dev_icon, "setColorFilter", 0xFFA6A6AE.toInt())
            views.setOnClickPendingIntent(R.id.dev_root, openApp(context))
            manager.updateAppWidget(id, views)
            return
        }
        val tile = WidgetTile.of(device, device.id in busy)
        views.setTextViewText(R.id.dev_name, device.name)
        views.setTextViewText(R.id.dev_state, if (device.room.isNotBlank()) "${device.room} · ${tile.stateText}" else tile.stateText)
        views.setInt(R.id.dev_root, "setBackgroundResource", if (tile.on) R.drawable.widget_device_bg_on else R.drawable.widget_background)
        views.setInt(R.id.dev_circle, "setColorFilter", tile.circleColor)
        views.setImageViewResource(R.id.dev_icon, if (device.isPlug) R.drawable.ic_plug else R.drawable.ic_bulb)
        views.setInt(R.id.dev_icon, "setColorFilter", tile.iconColor)
        views.setFloat(R.id.dev_root, "setAlpha", if (device.online) 1f else 0.5f)
        views.setContentDescription(R.id.dev_root, "${device.name}: ${tile.stateText}")
        views.setOnClickPendingIntent(
            R.id.dev_root,
            if (device.online) {
                PendingIntent.getBroadcast(
                    context, REQUEST_DEVICE + id,
                    receiverIntent(context, SmartHomeWidgetReceiver.ACTION_TOGGLE).putExtra(SmartHomeWidgetReceiver.EXTRA_DEVICE, device.id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            } else {
                // Offline: a tap refreshes instead of failing.
                PendingIntent.getBroadcast(
                    context, REQUEST_DEVICE + id, receiverIntent(context, SmartHomeWidgetReceiver.ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            },
        )
        manager.updateAppWidget(id, views)
    }

    private fun receiverIntent(context: Context, action: String) =
        Intent(context, SmartHomeWidgetReceiver::class.java).setAction(action)

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, REQUEST_OPEN_APP,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_SMART_HOME),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Taps, "alle an/aus" and refresh of the smart-home widgets. Not exported. */
class SmartHomeWidgetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TOGGLE -> toggle(context, intent.getStringExtra(EXTRA_DEVICE) ?: return)
            ACTION_ROOM -> room(context, intent.getStringExtra(EXTRA_ROOM) ?: return, intent.getBooleanExtra(EXTRA_ON, true))
            ACTION_REFRESH -> run(context) { SmartHomeWidgets.fetch(context) }
        }
    }

    /** Runs [block] under goAsync() (the process is not frozen meanwhile), budget 9 s. */
    private fun run(context: Context, block: suspend () -> Unit) {
        val pending = goAsync()
        SmartHomeWidgets.scope.launch {
            try {
                withTimeoutOrNull(9_000) { block() }
            } finally {
                SmartHomeWidgets.renderAll(context)
                pending.finish()
            }
        }
    }

    private fun toggle(context: Context, id: String) {
        if (!SmartHomeWidgets.busy.add(id)) return   // a second tap while switching would undo it
        SmartHomeWidgets.renderAll(context)
        val repo = TvRepository.get(context)
        run(context) {
            try {
                val result = repo.toggleDevice(id)
                SmartHomeWidgets.lastError = if (result == null) "Schalten fehlgeschlagen" else null
            } finally {
                SmartHomeWidgets.busy.remove(id)
            }
        }
    }

    private fun room(context: Context, room: String, on: Boolean) {
        val targets = SmartHomeWidgets.cached(context).filter { WidgetPrefs.roomName(it) == room && it.online && it.isOn != on }
        if (targets.isEmpty() || !SmartHomeWidgets.busy.addAll(targets.map { it.id })) return
        SmartHomeWidgets.renderAll(context)
        val repo = TvRepository.get(context)
        run(context) {
            try {
                val ok = coroutineScope { targets.map { d -> async { repo.setDevice(d.id, on) } }.awaitAll() }
                SmartHomeWidgets.lastError = if (ok.all { it }) null else "Nicht alles geschaltet"
            } finally {
                targets.forEach { SmartHomeWidgets.busy.remove(it.id) }
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.modernlghub.remote.action.SMARTHOME_TOGGLE"
        const val ACTION_REFRESH = "com.modernlghub.remote.action.SMARTHOME_REFRESH"
        const val ACTION_ROOM = "com.modernlghub.remote.action.SMARTHOME_ROOM"
        const val EXTRA_DEVICE = "device_id"
        const val EXTRA_ROOM = "room"
        const val EXTRA_ON = "on"
    }
}

/** Feeds the grid widgets (favourites or one room) from the cached device list. */
class SmartHomeWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(applicationContext, intent.getStringExtra(SmartHomeWidgets.EXTRA_ROOM))

    private class Factory(private val context: Context, private val room: String?) : RemoteViewsService.RemoteViewsFactory {
        private var devices: List<SmartDevice> = emptyList()

        override fun onCreate() = Unit
        override fun onDestroy() = Unit

        override fun onDataSetChanged() {
            val all = SmartHomeWidgets.cached(context)
            devices = if (room != null) all.filter { WidgetPrefs.roomName(it) == room }
            else WidgetPrefs.applyFavorites(all, WidgetPrefs(context).favorites)
        }

        override fun getCount() = devices.size
        override fun getViewTypeCount() = 1
        override fun hasStableIds() = true
        override fun getItemId(position: Int) = devices.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
        override fun getLoadingView(): RemoteViews? = null

        override fun getViewAt(position: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_smarthome_item)
            val d = devices.getOrNull(position) ?: return views
            val tile = WidgetTile.of(d, d.id in SmartHomeWidgets.busy)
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
