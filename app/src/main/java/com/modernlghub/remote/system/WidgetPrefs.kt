package com.modernlghub.remote.system

import android.content.Context
import android.content.SharedPreferences
import com.modernlghub.remote.data.SmartDevice

/**
 * Per-widget choices: which device a 1×1 device widget switches, which room a room widget shows,
 * and the favourites of the 2×2 smart-home widget. Widget ids are only valid on this phone; the
 * backup rules list only the main prefs file, so this one stays on the device.
 */
class WidgetPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun device(widgetId: Int): String? = prefs.getString("device_$widgetId", null)
    fun setDevice(widgetId: Int, id: String) = prefs.edit().putString("device_$widgetId", id).apply()

    fun room(widgetId: Int): String? = prefs.getString("room_$widgetId", null)
    fun setRoom(widgetId: Int, room: String) = prefs.edit().putString("room_$widgetId", room).apply()

    fun forget(widgetId: Int) = prefs.edit().remove("device_$widgetId").remove("room_$widgetId").apply()

    /** Device ids the 2×2 smart-home widget shows, in this order; empty = all devices. */
    var favorites: List<String>
        get() = prefs.getString(KEY_FAVORITES, "").orEmpty().split(SEP).filter { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_FAVORITES, value.distinct().joinToString(SEP)).apply()

    companion object {
        const val FILE = "widget_config"
        private const val KEY_FAVORITES = "favorites"
        private const val SEP = ","

        /** What the 2×2 widget shows: the favourites in their order (if any of them still exist), else everything. */
        fun applyFavorites(all: List<SmartDevice>, favorites: List<String>): List<SmartDevice> {
            if (favorites.isEmpty()) return all
            val byId = all.associateBy { it.id }
            val picked = favorites.mapNotNull { byId[it] }
            return picked.ifEmpty { all }
        }

        /** Rooms in hub order; devices without a room count as "Weitere". */
        fun rooms(all: List<SmartDevice>): List<String> = all.map { roomName(it) }.distinct()

        fun roomName(d: SmartDevice): String = d.room.ifBlank { "Weitere" }
    }
}
