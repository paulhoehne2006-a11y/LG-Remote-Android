package com.modernlghub.remote.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.modernlghub.remote.data.EchoReply
import com.modernlghub.remote.data.EchoStatus
import com.modernlghub.remote.data.TimerChange
import com.modernlghub.remote.data.TvPreferences
import com.modernlghub.remote.data.TvState
import com.modernlghub.remote.ui.components.Badge
import com.modernlghub.remote.ui.components.PrimaryButton
import com.modernlghub.remote.ui.components.RoundButton
import com.modernlghub.remote.ui.components.ScreenHeader
import com.modernlghub.remote.ui.components.SectionLabel
import com.modernlghub.remote.ui.components.Skeleton
import com.modernlghub.remote.ui.components.StateAction
import com.modernlghub.remote.ui.components.StatePanel
import com.modernlghub.remote.ui.components.StatusDot
import com.modernlghub.remote.ui.components.card
import com.modernlghub.remote.ui.components.fieldColors
import com.modernlghub.remote.ui.theme.Shape
import com.modernlghub.remote.ui.theme.Spacing
import com.modernlghub.remote.ui.theme.StatusOff
import com.modernlghub.remote.ui.theme.StatusOn
import com.modernlghub.remote.ui.theme.StatusWarn
import com.modernlghub.remote.ui.theme.Surface1
import com.modernlghub.remote.ui.theme.TextPrimary
import com.modernlghub.remote.ui.theme.TextSecondary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val STATUS_INTERVAL_MS = 5_000L

/** What the camera card shows. */
sealed interface CameraView {
    data object Off : CameraView
    data object Starting : CameraView
    data class Live(val picture: ImageBitmap) : CameraView
    data class Ended(val reason: String) : CameraView
}

data class HomeUi(
    val hasAddress: Boolean,
    /** Null until the first answer. */
    val reply: EchoReply? = null,
    val searching: Boolean = false,
    val searchFailed: Boolean = false,
    /** True after a typed code was turned down. */
    val codeRejected: Boolean = false,
    val camera: CameraView = CameraView.Off,
    /** A timer or alarm is on its way to the Echo Show. */
    val timersBusy: Boolean = false,
    /** Why the last change to the timers did not work. */
    val timersProblem: String? = null,
)

/** State of the "Zuhause" tab. The camera only plays while the tab is visible. */
@Stable
class HomeController(
    private val scope: CoroutineScope,
    private val prefs: TvPreferences,
    private val loadStatus: suspend () -> EchoReply,
    private val playCamera: suspend ((ByteArray, Int) -> Unit) -> EchoReply?,
    private val sendTimers: suspend (TimerChange) -> EchoReply,
    private val findEcho: suspend () -> String?,
    private val onAddressFound: () -> Unit,
) {
    var ui by mutableStateOf(HomeUi(hasAddress = prefs.echoHubUrl.isNotBlank()))
        private set
    private var cameraJob: Job? = null
    private var timerChanges = 0

    suspend fun refresh() {
        val hasAddress = prefs.echoHubUrl.isNotBlank()
        val changesBefore = timerChanges
        var reply = if (hasAddress) loadStatus() else null
        if (timerChanges != changesBefore) return // this status is older than the timer that was just set
        // One lost status answer must not hide a picture that is still playing
        val playing = ui.camera is CameraView.Live || ui.camera is CameraView.Starting
        if (reply == EchoReply.Offline && playing) reply = ui.reply
        ui = ui.copy(hasAddress = hasAddress, reply = reply, codeRejected = ui.codeRejected && reply == EchoReply.NeedsCode)
    }

    fun retry() {
        ui = ui.copy(reply = null)
        scope.launch { refresh() }
    }

    fun search() {
        ui = ui.copy(searching = true, searchFailed = false)
        scope.launch {
            val found = findEcho()
            if (found != null) {
                prefs.echoHubUrl = found
                onAddressFound()
            }
            ui = ui.copy(searching = false, searchFailed = found == null)
            refresh()
        }
    }

    fun enterCode(code: String) {
        prefs.echoPairCode = code
        scope.launch {
            refresh()
            ui = ui.copy(codeRejected = ui.reply == EchoReply.NeedsCode)
        }
    }

    fun startCamera() {
        cameraJob?.cancel()
        ui = ui.copy(camera = CameraView.Starting)
        cameraJob = scope.launch {
            val job = coroutineContext[Job]
            val end = playCamera { jpeg, rotation ->
                val picture = decode(jpeg, rotation + prefs.cameraTurn) ?: return@playCamera
                scope.launch { if (job?.isActive == true) ui = ui.copy(camera = CameraView.Live(picture)) }
            }
            ui = ui.copy(camera = CameraView.Ended(reasonOf(end)))
            if (end == EchoReply.NeedsCode) refresh()
        }
    }

    fun stopCamera() {
        cameraJob?.cancel()
        cameraJob = null
        ui = ui.copy(camera = CameraView.Off)
    }

    fun changeTimers(change: TimerChange) {
        if (ui.timersBusy) return
        timerChanges++
        ui = ui.copy(timersBusy = true, timersProblem = null)
        scope.launch {
            val reply = sendTimers(change)
            timerChanges++
            ui = when (reply) {
                is EchoReply.Ok, EchoReply.NeedsCode -> ui.copy(timersBusy = false, reply = reply)
                EchoReply.TooOld -> ui.copy(timersBusy = false, timersProblem = TIMERS_TOO_OLD)
                EchoReply.Offline -> ui.copy(timersBusy = false, timersProblem = "Keine Antwort vom Echo Show. Schau in der Liste nach, ob es geklappt hat.")
                is EchoReply.Refused -> ui.copy(timersBusy = false, timersProblem = reply.reason)
            }
        }
    }

    fun turnCamera() {
        prefs.cameraTurn += 90
    }

    private fun reasonOf(end: EchoReply?): String = when (end) {
        is EchoReply.Refused -> end.reason
        EchoReply.NeedsCode -> "Der Code stimmt nicht mehr"
        EchoReply.TooOld -> "Der Echo Show kennt die Kamera noch nicht"
        else -> "Die Verbindung ist abgerissen"
    }

    private fun decode(jpeg: ByteArray, rotation: Int): ImageBitmap? {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val turn = rotation.mod(360)
        if (turn == 0) return bitmap.asImageBitmap()
        val matrix = Matrix().apply { postRotate(turn.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).asImageBitmap()
    }
}

/** Everything at home at a glance: the Echo Show with its live camera, and the TV. */
@Composable
fun HomeScreen(home: HomeController, tv: TvState, modifier: Modifier = Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(home, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                home.refresh()
                delay(STATUS_INTERVAL_MS)
            }
        }
    }
    // Leaving the tab or the app ends the picture, so the camera at home never runs unnoticed.
    LifecycleStartEffect(home) { onStopOrDispose { home.stopCamera() } }
    val view = LocalView.current
    val watching = home.ui.camera is CameraView.Live
    DisposableEffect(watching) {
        view.keepScreenOn = watching
        onDispose { view.keepScreenOn = false }
    }
    HomeContent(
        ui = home.ui, tv = tv, modifier = modifier,
        onRetry = home::retry, onSearch = home::search, onCode = home::enterCode,
        onStartCamera = home::startCamera, onStopCamera = home::stopCamera, onTurnCamera = home::turnCamera,
        onTimers = home::changeTimers,
    )
}

@Composable
fun HomeContent(
    ui: HomeUi,
    tv: TvState,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {},
    onSearch: () -> Unit = {},
    onCode: (String) -> Unit = {},
    onStartCamera: () -> Unit = {},
    onStopCamera: () -> Unit = {},
    onTurnCamera: () -> Unit = {},
    onTimers: (TimerChange) -> Unit = {},
) {
    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = Spacing.ContentMaxWidth)
                .verticalScroll(rememberScrollState())
                .padding(start = Spacing.Gutter, end = Spacing.Gutter, top = Spacing.s, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            ScreenHeader("Zuhause", subtitle = "Echo Show und Fernseher")
            SectionLabel("Echo Show")
            val panel = Modifier.fillMaxWidth().card()
            when (val reply = ui.reply) {
                is EchoReply.Ok -> {
                    CameraCard(ui.camera, reply.status, onStartCamera, onStopCamera, onTurnCamera)
                    TimersCard(reply.status, ui.timersBusy, ui.timersProblem, onTimers)
                    EchoCard(reply.status)
                }
                EchoReply.NeedsCode -> CodeCard(ui.codeRejected, onCode)
                EchoReply.TooOld -> StatePanel(
                    title = "Echo Show braucht ein Update",
                    body = "Die App auf dem Echo Show kann noch keinen Status und keine Kamera senden.",
                    icon = Icons.Rounded.SystemUpdate, tint = StatusWarn,
                    primary = StateAction("Erneut versuchen", Icons.Rounded.Refresh, onRetry),
                    modifier = panel,
                )
                EchoReply.Offline, is EchoReply.Refused -> StatePanel(
                    title = "Echo Show nicht erreichbar",
                    body = (reply as? EchoReply.Refused)?.reason
                        ?: "Unterwegs muss das VPN nach Hause an sein.",
                    icon = Icons.Rounded.CloudOff, tint = StatusOff,
                    primary = StateAction("Erneut versuchen", Icons.Rounded.Refresh, onRetry),
                    secondary = listOf(StateAction("Neu suchen", Icons.Rounded.Search, onSearch)),
                    modifier = panel,
                )
                null -> if (ui.hasAddress && !ui.searching) {
                    Skeleton(Modifier.fillMaxWidth().aspectRatio(4f / 3f), Shape.Card)
                } else {
                    StatePanel(
                        title = if (ui.searching) "Suche den Echo Show …" else "Echo Show verbinden",
                        body = if (ui.searchFailed) "Nicht gefunden. Das Handy muss zum Suchen im selben WLAN sein, nicht nur im VPN."
                        else "Einmal zu Hause im WLAN suchen, danach klappt es auch unterwegs über das VPN.",
                        icon = Icons.Rounded.Search, busy = ui.searching,
                        primary = if (ui.searching) null else StateAction("Suchen", Icons.Rounded.Search, onSearch),
                        modifier = panel,
                    )
                }
            }
            SectionLabel("Fernseher", Modifier.padding(top = Spacing.s))
            TvCard(tv)
        }
    }
}

@Composable
private fun CodeCard(rejected: Boolean, onCode: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    val complete = code.count { it.isLetterOrDigit() } == 8
    Column(Modifier.fillMaxWidth().card().padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Text("Code eingeben", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        Text(
            "Er steht auf dem Echo Show unter System → Handy-App. Du brauchst ihn nur einmal. Gib ihn nur zu Hause oder über dein VPN ein.",
            style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.uppercase().take(9) },
            singleLine = true,
            placeholder = { Text("ABCD-2345") },
            isError = rejected,
            supportingText = if (rejected) { { Text("Dieser Code stimmt nicht.") } } else null,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (complete) onCode(code) }),
            colors = fieldColors(),
            shape = Shape.Control,
            modifier = Modifier.fillMaxWidth(),
        )
        PrimaryButton("Verbinden", enabled = complete) { onCode(code) }
    }
}

@Composable
private fun CameraCard(camera: CameraView, status: EchoStatus, onStart: () -> Unit, onStop: () -> Unit, onTurn: () -> Unit) {
    val ratio = (camera as? CameraView.Live)?.picture?.let { it.width.toFloat() / it.height } ?: (4f / 3f)
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).clip(Shape.Card).background(Surface1),
        contentAlignment = Alignment.Center,
    ) {
        val start = StateAction("Kamera ansehen", Icons.Rounded.Videocam, onStart)
        when {
            camera is CameraView.Live -> {
                Image(camera.picture, "Live-Bild vom Echo Show", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                Badge("LIVE", Modifier.align(Alignment.TopStart).padding(Spacing.m), color = StatusOff)
                Row(Modifier.align(Alignment.BottomEnd).padding(Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    val dark = Color.Black.copy(alpha = 0.6f)
                    RoundButton(Icons.AutoMirrored.Rounded.RotateRight, "Bild drehen", size = 44.dp, iconSize = 22.dp, container = dark, onClick = onTurn)
                    RoundButton(Icons.Rounded.Stop, "Kamera beenden", size = 44.dp, iconSize = 22.dp, container = dark, onClick = onStop)
                }
            }
            camera is CameraView.Starting -> CircularProgressIndicator(color = TextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            !status.cameraExists -> StatePanel("Keine Kamera", "Der Echo Show meldet keine Kamera.", icon = Icons.Rounded.VideocamOff, tint = TextSecondary)
            !status.cameraAllowed -> StatePanel(
                "Kamera ist ausgeschaltet", "Einschalten auf dem Echo Show unter System → Handy-App.",
                icon = Icons.Rounded.VideocamOff, tint = TextSecondary,
            )
            camera is CameraView.Ended -> StatePanel(
                "Kein Bild", camera.reason, icon = Icons.Rounded.VideocamOff, tint = StatusWarn,
                primary = start.copy(label = "Erneut versuchen"),
            )
            else -> StatePanel("Live-Kamera", "Auf dem Echo Show steht dann „Kamera ist live“.", icon = Icons.Rounded.Videocam, primary = start)
        }
    }
}

@Composable
private fun EchoCard(s: EchoStatus) = StatCard(if (s.voiceOk) StatusOn else StatusWarn, s.voice.ifBlank { "Verbunden" }) {
    if (s.music.isNotEmpty()) Stat("Musik", s.music)
    if (s.lampsTotal > 0) Stat("Lampen", if (s.lampsOn == 0) "Alle aus" else "${s.lampsOn} von ${s.lampsTotal} an")
    s.wifiDbm?.let { Stat("WLAN", "${wifiWord(it)} ($it dBm)") }
    processor(s.cpuPercent, s.tempC)?.let { Stat("Prozessor", it) }
    usage(s.memoryFreeMb, s.memoryTotalMb)?.let { Stat("Arbeitsspeicher", it) }
    usage(s.storageFreeMb, s.storageTotalMb)?.let { Stat("Speicher", it) }
    s.uptimeSec?.let { Stat("Läuft seit", duration(it)) }
    Stat("Verbindung zum Fernseher", if (s.seesTv) "Steht" else "Keine")
    if (s.lastCrash.isNotBlank()) Stat("Letzter Absturz", s.lastCrash)
    if (s.version.isNotBlank()) Stat("Version", s.version)
}

@Composable
private fun TvCard(tv: TvState) {
    val (color, line) = statusLine(tv)
    StatCard(color, line) {
        if (tv.isOn) {
            Stat("Lautstärke", if (tv.status.audio.muted) "Stumm" else "${tv.status.audio.volume} %")
            Stat("Ton über", tv.status.audio.outputLabel)
            processor(tv.status.cpuPercent, null)?.let { Stat("Prozessor", it) }
        }
    }
}

/** Load and temperature, as far as the device tells them. */
internal fun processor(cpuPercent: Int?, tempC: Int?): String? =
    listOfNotNull(cpuPercent?.let { "$it %" }, tempC?.let { "$it °C" }).joinToString(" · ").ifEmpty { null }

@Composable
private fun StatCard(color: Color, headline: String, rows: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().card().padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(color, pulsing = false)
            Spacer(Modifier.width(10.dp))
            Text(headline, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        }
        rows()
    }
}

@Composable
private fun Stat(name: String, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, textAlign = TextAlign.End, maxLines = 3, modifier = Modifier.weight(1f))
    }
}

internal fun wifiWord(dbm: Int) = when {
    dbm >= -60 -> "Sehr gut"
    dbm >= -70 -> "Gut"
    dbm >= -80 -> "Schwach"
    else -> "Sehr schwach"
}

internal fun usage(freeMb: Int?, totalMb: Int?): String? {
    if (freeMb == null || totalMb == null || totalMb <= 0) return null
    fun size(mb: Int) = if (mb >= 1024) String.format(Locale.GERMAN, "%.1f GB", mb / 1024f) else "$mb MB"
    return "${size(freeMb)} von ${size(totalMb)} frei"
}

internal fun duration(seconds: Long): String {
    val days = seconds / 86_400
    val hours = seconds % 86_400 / 3600
    val minutes = seconds % 3600 / 60
    return when {
        days > 0 -> "$days ${if (days == 1L) "Tag" else "Tagen"}, $hours Std."
        hours > 0 -> "$hours Std. $minutes Min."
        else -> "$minutes Min."
    }
}
