package com.modernlghub.remote.data

import com.modernlghub.remote.system.WidgetTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetAndUpdateTest {

    private val body = requireNotNull(javaClass.getResource("/hub/smarthome_devices.json")).readText()

    @Test
    fun `cache change switches one device and keeps the rest`() {
        val before = SmartHomeCache.devices(body)
        val after = SmartHomeCache.devices(SmartHomeCache.withChange(body, before[0].id, on = false))
        assertFalse(after[0].isOn)
        assertEquals(before.drop(1), after.drop(1))
        assertEquals(before[0].copy(isOn = false), after[0])
    }

    @Test
    fun `cache change with colour drops the white tone`() {
        val id = SmartHomeCache.devices(body)[1].id
        val d = SmartHomeCache.devices(SmartHomeCache.withChange(body, id, on = true, brightness = 30, color = "#00ff00"))[1]
        assertEquals(30, d.brightness)
        assertEquals(0x00FF00, d.rgb)
        assertNull(d.kelvin)
    }

    @Test
    fun `cache tolerates unknown ids and broken data`() {
        assertEquals(body, SmartHomeCache.withChange(body, "nope", on = true))
        assertEquals("kaputt", SmartHomeCache.withChange("kaputt", "x", on = true))
        assertTrue(SmartHomeCache.devices("").isEmpty())
        assertTrue(SmartHomeCache.devices("{}").isEmpty())
    }

    @Test
    fun `widget tiles`() {
        val (bar, ceiling, plug, offline) = SmartHomeCache.devices(body)
        val barTile = WidgetTile.of(bar, busy = false)
        assertTrue(barTile.on)
        assertEquals("An · 55 %", barTile.stateText)
        assertEquals(0xFFFF2800.toInt(), barTile.circleColor)
        assertEquals("…", WidgetTile.of(ceiling, busy = true).stateText)
        assertEquals("An", WidgetTile.of(plug, busy = false).stateText)
        val off = WidgetTile.of(offline, busy = false)
        assertFalse(off.on)
        assertEquals("Offline", off.stateText)
        // Dark lamp colour gets a white icon, light colour a black one.
        assertEquals(0xFFFFFFFF.toInt(), WidgetTile.of(bar.copy(color = "#1020a0"), false).iconColor)
        assertEquals(0xFF000000.toInt(), WidgetTile.of(bar.copy(color = "#ffe0a0"), false).iconColor)
    }

    @Test
    fun `update info from CI version json`() {
        val info = UpdateInfo.parse("""{"versionCode": 9, "versionName": "2.5.0", "sha": "abc", "size": 4200}""")!!
        assertEquals(UpdateInfo(9, "2.5.0", 4200), info)
        assertTrue(AppUpdater.isNewer(info, installed = 8))
        assertFalse(AppUpdater.isNewer(info, installed = 9))
        assertNull(UpdateInfo.parse("<html>404</html>"))
        assertNull(UpdateInfo.parse("""{"versionName": "x"}"""))
    }
}

class WidgetPrefsTest {
    private val all = SmartHomeCache.devices(requireNotNull(javaClass.getResource("/hub/smarthome_devices.json")).readText())

    @org.junit.Test
    fun `favourites pick and order the devices, unknown ids are skipped`() {
        val ids = all.map { it.id }
        val picked = com.modernlghub.remote.system.WidgetPrefs.applyFavorites(all, listOf(ids[2], "weg", ids[0]))
        org.junit.Assert.assertEquals(listOf(ids[2], ids[0]), picked.map { it.id })
    }

    @org.junit.Test
    fun `no or only stale favourites show everything`() {
        org.junit.Assert.assertEquals(all, com.modernlghub.remote.system.WidgetPrefs.applyFavorites(all, emptyList()))
        org.junit.Assert.assertEquals(all, com.modernlghub.remote.system.WidgetPrefs.applyFavorites(all, listOf("weg")))
    }

    @org.junit.Test
    fun `rooms in hub order`() {
        org.junit.Assert.assertEquals(listOf("Wohnzimmer", "Schlafzimmer", "Büro"), com.modernlghub.remote.system.WidgetPrefs.rooms(all))
        org.junit.Assert.assertEquals("Weitere", com.modernlghub.remote.system.WidgetPrefs.roomName(all[0].copy(room = "")))
    }
}
