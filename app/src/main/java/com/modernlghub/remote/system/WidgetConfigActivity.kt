package com.modernlghub.remote.system

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import com.modernlghub.remote.data.SmartDevice
import com.modernlghub.remote.data.TvRepository
import com.modernlghub.remote.ui.components.OptionRow
import com.modernlghub.remote.ui.components.SecondaryButton
import com.modernlghub.remote.ui.theme.ModernLgTheme
import com.modernlghub.remote.ui.theme.Obsidian
import com.modernlghub.remote.ui.theme.Spacing
import com.modernlghub.remote.ui.theme.TextSecondary

/**
 * Shown by the launcher when a [DeviceWidgetProvider] (pick a device) or [RoomWidgetProvider]
 * (pick a room) is placed, and again on "Einstellungen" of a placed widget (reconfigurable).
 *
 * Exported because the launcher starts it; it only acts on a widget id that belongs to one of
 * our two providers, everything else just closes it.
 */
class WidgetConfigActivity : ComponentActivity() {

    private enum class Mode { DEVICE, ROOM }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Obsidian.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Obsidian.toArgb()),
        )
        super.onCreate(savedInstanceState)
        // Backing out leaves the widget unplaced.
        setResult(RESULT_CANCELED)

        val widgetId = runCatching { intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) }
            .getOrNull() ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val provider = runCatching { AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider }.getOrNull()
        val mode = when {
            provider == null || provider.packageName != packageName -> null
            provider.className == DeviceWidgetProvider::class.java.name -> Mode.DEVICE
            provider.className == RoomWidgetProvider::class.java.name -> Mode.ROOM
            else -> null
        }
        if (mode == null) {
            finish()
            return
        }
        val repo = TvRepository.get(this)
        val prefs = WidgetPrefs(this)

        fun done() {
            SmartHomeWidgets.renderAll(this)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
            finish()
        }

        setContent {
            ModernLgTheme {
                var devices by remember { mutableStateOf(SmartHomeWidgets.cached(this)) }
                var loading by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                suspend fun load() {
                    loading = true
                    val fresh = repo.smartDevices()
                    failed = fresh == null && devices.isEmpty()
                    if (fresh != null) devices = fresh
                    loading = false
                }
                LaunchedEffect(Unit) { load() }

                ConfigContent(
                    title = if (mode == Mode.DEVICE) "Welches Gerät?" else "Welcher Raum?",
                    devices = devices,
                    rooms = mode == Mode.ROOM,
                    selectedDevice = prefs.device(widgetId),
                    selectedRoom = prefs.room(widgetId),
                    loading = loading,
                    failed = failed,
                    onDevice = { prefs.setDevice(widgetId, it.id); done() },
                    onRoom = { prefs.setRoom(widgetId, it); done() },
                    onCancel = { finish() },
                )
            }
        }
    }
}

@Composable
private fun ConfigContent(
    title: String,
    devices: List<SmartDevice>,
    rooms: Boolean,
    selectedDevice: String?,
    selectedRoom: String?,
    loading: Boolean,
    failed: Boolean,
    onDevice: (SmartDevice) -> Unit,
    onRoom: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.Gutter, vertical = Spacing.l),
    ) {
        Column(Modifier.widthIn(max = Spacing.ContentMaxWidth)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(Spacing.s))
            val hint = when {
                loading && devices.isEmpty() -> "Frage den Hub nach den Geräten …"
                failed -> "Der Hub antwortet nicht. Bist du im WLAN zu Hause?"
                devices.isEmpty() -> "Auf dem Hub sind keine Geräte eingetragen."
                else -> null
            }
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Spacer(Modifier.height(Spacing.m))
            if (rooms) {
                WidgetPrefs.rooms(devices).forEach { room ->
                    val inRoom = devices.filter { WidgetPrefs.roomName(it) == room }
                    OptionRow(room, inRoom.joinToString(", ") { it.name }, selected = room == selectedRoom) { onRoom(room) }
                }
            } else {
                devices.forEach { d ->
                    OptionRow(d.name, listOfNotNull(d.room.ifBlank { null }, if (d.isPlug) "Steckdose" else "Lampe").joinToString(" · "), selected = d.id == selectedDevice) {
                        onDevice(d)
                    }
                }
            }
            Spacer(Modifier.height(Spacing.l))
            SecondaryButton("Abbrechen", onClick = onCancel)
        }
    }
}
