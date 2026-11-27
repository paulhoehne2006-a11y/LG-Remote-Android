package com.modernlghub.remote.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Edits the cached hub device list (raw JSON of /api/smarthome/devices) after a switch, so the
 * widget shows the new state right away. Unknown fields are kept as the hub sent them.
 */
object SmartHomeCache {

    /** [body] with device [id] switched to [on] (and brightness / colour if given); unchanged if not found or broken. */
    fun withChange(body: String, id: String, on: Boolean, brightness: Int? = null, color: String? = null): String {
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return body
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) continue
            o.put("state", if (on) "on" else "off")
            brightness?.let { o.put("brightness", it) }
            color?.let { o.put("color", it); o.put("kelvin", JSONObject.NULL) }
            found = true
        }
        return if (found) arr.toString() else body
    }

    /** Devices from the cache; empty when there is none or it cannot be read. */
    fun devices(body: String): List<SmartDevice> =
        if (body.isBlank()) emptyList() else runCatching { SmartDevice.parseList(body) }.getOrDefault(emptyList())
}
