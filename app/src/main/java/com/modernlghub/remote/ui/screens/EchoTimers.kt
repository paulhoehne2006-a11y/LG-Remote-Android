package com.modernlghub.remote.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.modernlghub.remote.data.EchoStatus
import com.modernlghub.remote.data.EchoTimer
import com.modernlghub.remote.data.TimerChange
import com.modernlghub.remote.ui.components.InlineNotice
import com.modernlghub.remote.ui.components.PrimaryButton
import com.modernlghub.remote.ui.components.RemoteSheet
import com.modernlghub.remote.ui.components.RoundButton
import com.modernlghub.remote.ui.components.SecondaryButton
import com.modernlghub.remote.ui.components.SheetTitle
import com.modernlghub.remote.ui.components.ToggleChip
import com.modernlghub.remote.ui.components.card
import com.modernlghub.remote.ui.components.fieldColors
import com.modernlghub.remote.ui.theme.Shape
import com.modernlghub.remote.ui.theme.Spacing
import com.modernlghub.remote.ui.theme.StatusWarn
import com.modernlghub.remote.ui.theme.Surface2
import com.modernlghub.remote.ui.theme.TextPrimary
import com.modernlghub.remote.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal const val TIMERS_TOO_OLD = "Zum Stellen braucht die App auf dem Echo Show ein Update."
private const val MAX_TIMER_MINUTES = 24 * 60
private const val MAX_NAME = 40
private val TIMER_MINUTES = listOf(5, 10, 15, 20, 30, 60)

private enum class TimerSheet { ALARM, COUNTDOWN }

/** Timers and alarms of the Echo Show, with buttons to set new ones. */
@Composable
internal fun TimersCard(status: EchoStatus, busy: Boolean, problem: String?, onChange: (TimerChange) -> Unit) {
    var sheet by rememberSaveable { mutableStateOf<TimerSheet?>(null) }
    var deleting by remember { mutableStateOf<EchoTimer?>(null) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(5_000)
            value = System.currentTimeMillis()
        }
    }
    Column(Modifier.fillMaxWidth().card().padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Text("Wecker und Timer", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        if (status.timers.isEmpty()) Text("Nichts gestellt", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        status.timers.forEach { timer -> TimerRow(timer, now, enabled = !busy) { deleting = timer } }
        problem?.let { InlineNotice(it, Modifier.fillMaxWidth(), tint = StatusWarn) }
        if (status.timersSettable) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                SecondaryButton("Wecker", Modifier.weight(1f), Icons.Rounded.Alarm, enabled = !busy) { sheet = TimerSheet.ALARM }
                SecondaryButton("Timer", Modifier.weight(1f), Icons.Rounded.Timer, enabled = !busy) { sheet = TimerSheet.COUNTDOWN }
            }
        } else if (problem == null) {
            InlineNotice(TIMERS_TOO_OLD, Modifier.fillMaxWidth())
        }
    }
    val close = { sheet = null }
    val set = { change: TimerChange ->
        close()
        onChange(change)
    }
    when (sheet) {
        TimerSheet.ALARM -> RemoteSheet(close) { AlarmForm(set) }
        TimerSheet.COUNTDOWN -> RemoteSheet(close) { CountdownForm(set) }
        null -> Unit
    }
    deleting?.let { timer ->
        RemoteSheet({ deleting = null }) {
            SheetTitle("${kindOf(timer)} löschen?", clock(timer.endAt) + nameOf(timer.label))
            PrimaryButton("Löschen", Modifier.fillMaxWidth()) {
                deleting = null
                timer.id?.let { onChange(TimerChange.Delete(it)) }
            }
        }
    }
}

@Composable
private fun TimerRow(timer: EchoTimer, now: Long, enabled: Boolean, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Icon(if (timer.isAlarm) Icons.Rounded.Alarm else Icons.Rounded.Timer, kindOf(timer), tint = TextSecondary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(clock(timer.endAt) + nameOf(timer.label), style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Text(ringsIn(timer.endAt, now), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        if (timer.id != null) {
            RoundButton(
                Icons.Rounded.Close, "${kindOf(timer)} löschen", size = 36.dp, iconSize = 18.dp,
                container = Surface2, tint = TextSecondary, enabled = enabled, onClick = onDelete,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmForm(onSet: (TimerChange) -> Unit) {
    val time = rememberTimePickerState(initialHour = 7, initialMinute = 0, is24Hour = true)
    var name by rememberSaveable { mutableStateOf("") }
    val now = System.currentTimeMillis()
    SheetTitle("Wecker stellen", "Der Echo Show klingelt einmal, ${ringsIn(nextAt(time.hour, time.minute, now), now)}")
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        TimePicker(time, colors = TimePickerDefaults.colors(clockDialColor = Surface2, containerColor = Color.Transparent))
        NameField(name) { name = it }
        PrimaryButton("Stellen", Modifier.fillMaxWidth()) { onSet(TimerChange.Alarm(time.hour, time.minute, name.trim())) }
    }
}

@Composable
internal fun CountdownForm(onSet: (TimerChange) -> Unit) {
    var minutes by rememberSaveable { mutableStateOf("10") }
    var name by rememberSaveable { mutableStateOf("") }
    val length = minutes.toIntOrNull()?.takeIf { it in 1..MAX_TIMER_MINUTES }
    SheetTitle("Timer stellen", "Er läuft und klingelt auf dem Echo Show.")
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        TIMER_MINUTES.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                row.forEach { ToggleChip("$it Min.", active = length == it, modifier = Modifier.weight(1f)) { minutes = "$it" } }
            }
        }
        OutlinedTextField(
            value = minutes,
            onValueChange = { text -> minutes = text.filter(Char::isDigit).take(4) },
            label = { Text("Minuten") },
            isError = minutes.isNotEmpty() && length == null,
            supportingText = if (minutes.isNotEmpty() && length == null) { { Text("1 bis $MAX_TIMER_MINUTES Minuten") } } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            colors = fieldColors(filled = false), shape = Shape.Control, modifier = Modifier.fillMaxWidth(),
        )
        NameField(name) { name = it }
        PrimaryButton("Starten", Modifier.fillMaxWidth(), enabled = length != null) {
            length?.let { onSet(TimerChange.Countdown(it, name.trim())) }
        }
    }
}

@Composable
private fun NameField(name: String, onName: (String) -> Unit) = OutlinedTextField(
    value = name,
    onValueChange = { onName(it.take(MAX_NAME)) },
    label = { Text("Name (optional)") },
    singleLine = true,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    colors = fieldColors(filled = false), shape = Shape.Control, modifier = Modifier.fillMaxWidth(),
)

private fun kindOf(timer: EchoTimer) = if (timer.isAlarm) "Wecker" else "Timer"

private fun nameOf(label: String) = if (label.isBlank() || label == "Wecker" || label == "Timer") "" else " · $label"

private fun clock(at: Long) = SimpleDateFormat("HH:mm", Locale.GERMAN).format(Date(at))

/** "in 8 Std. 39 Min.", rounded up to full minutes. */
internal fun ringsIn(at: Long, now: Long): String {
    val minutes = (at - now + 59_999L).coerceAtLeast(0) / 60_000L
    return if (minutes == 0L) "jetzt" else "in ${duration(minutes * 60)}"
}

/** When the clock next reads this time. */
internal fun nextAt(hour: Int, minute: Int, now: Long): Long = Calendar.getInstance().run {
    timeInMillis = now
    set(Calendar.HOUR_OF_DAY, hour)
    set(Calendar.MINUTE, minute)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
    if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
    timeInMillis
}
