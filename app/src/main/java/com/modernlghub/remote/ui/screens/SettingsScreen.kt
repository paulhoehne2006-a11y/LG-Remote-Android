package com.modernlghub.remote.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import android.net.Uri
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modernlghub.remote.data.AppUpdater
import com.modernlghub.remote.data.EchoReminderClient
import com.modernlghub.remote.data.SmartDevice
import com.modernlghub.remote.data.SmartHomeCache
import com.modernlghub.remote.system.SmartHomeWidgetProvider
import com.modernlghub.remote.system.WidgetPrefs
import com.modernlghub.remote.data.UpdateInfo
import com.modernlghub.remote.data.UpdateState
import com.modernlghub.remote.data.target
import com.modernlghub.remote.BuildConfig
import com.modernlghub.remote.R
import com.modernlghub.remote.data.Connection
import com.modernlghub.remote.data.TvAction
import com.modernlghub.remote.data.TvRepository
import com.modernlghub.remote.data.TvState
import com.modernlghub.remote.system.TvPresenceService
import com.modernlghub.remote.system.TvRemoteWidgetProvider
import com.modernlghub.remote.ui.components.InlineNotice
import com.modernlghub.remote.ui.components.PrimaryButton
import com.modernlghub.remote.ui.components.RoundButton
import com.modernlghub.remote.ui.components.SecondaryButton
import com.modernlghub.remote.ui.components.SectionLabel
import com.modernlghub.remote.ui.components.StatusDot
import com.modernlghub.remote.ui.components.card
import com.modernlghub.remote.ui.components.fieldColors
import com.modernlghub.remote.ui.components.pressable
import com.modernlghub.remote.ui.theme.Accent
import com.modernlghub.remote.ui.theme.Hairline
import com.modernlghub.remote.ui.theme.Shape
import com.modernlghub.remote.ui.theme.Spacing
import com.modernlghub.remote.ui.theme.StatusOff
import com.modernlghub.remote.ui.theme.StatusOn
import com.modernlghub.remote.ui.theme.StatusWarn
import com.modernlghub.remote.ui.theme.Surface1
import com.modernlghub.remote.ui.theme.TextPrimary
import com.modernlghub.remote.ui.theme.TextSecondary
import com.modernlghub.remote.ui.theme.TextTertiary
import kotlinx.coroutines.launch

/** A short result line under a settings group (green = done, red = problem). */
data class Feedback(val ok: Boolean, val text: String)

/** Wires [SettingsContent] to the preferences and the system. */
@Composable
fun SettingsScreen(repo: TvRepository, state: TvState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = repo.prefs
    val scope = rememberCoroutineScope()

    // Saveable: a half-typed address survives rotation.
    var address by rememberSaveable { mutableStateOf(prefs.tvIp) }
    // Null until something is typed: the app also finds the token and the Echo Show itself, and an old value must not undo that.
    var typedToken by rememberSaveable { mutableStateOf<String?>(null) }
    var typedEchoUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var mac by rememberSaveable { mutableStateOf(prefs.tvMac) }
    var connectionFeedback by remember { mutableStateOf<Feedback?>(null) }
    var pairingFeedback by remember { mutableStateOf<Feedback?>(null) }
    var searching by remember { mutableStateOf(false) }
    var haptics by remember { mutableStateOf(prefs.hapticFeedbackEnabled) }
    var hwVolume by remember { mutableStateOf(prefs.hardwareVolumeEnabled) }
    var live by remember { mutableStateOf(prefs.liveNotificationEnabled) }
    var remindersEnabled by remember { mutableStateOf(prefs.remindersEnabled) }
    var echoToken by rememberSaveable { mutableStateOf(prefs.echoHubToken) }
    var ntfyTopic by rememberSaveable { mutableStateOf(prefs.ntfyTopic) }
    var ntfyBaseUrl by rememberSaveable { mutableStateOf(prefs.ntfyBaseUrl) }
    var echoSearching by remember { mutableStateOf(false) }
    var echoFeedback by remember { mutableStateOf<Feedback?>(null) }
    var pendingLivePermission by remember { mutableStateOf(false) }
    var slots by remember { mutableStateOf(prefs.widgetSlots()) }
    val update by AppUpdater.state.collectAsStateWithLifecycle()
    val widgetPrefs = remember { WidgetPrefs(context) }
    val widgetDevices = remember { SmartHomeCache.devices(prefs.smartHomeCache) }
    var favorites by remember { mutableStateOf(widgetPrefs.favorites) }
    fun notificationsAllowed() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var notificationsBlocked by remember { mutableStateOf((live || remindersEnabled) && !notificationsAllowed()) }

    val dirty = (address.isNotBlank() && address.trim() != prefs.tvIp) || typedToken?.let { it.trim() != prefs.hubToken } == true
    val normalizedNtfyBaseInput = EchoReminderClient.normalizeNtfyBaseUrl(ntfyBaseUrl)
    val echoDirty = typedEchoUrl?.let { it.trim() != prefs.echoHubUrl } == true ||
        echoToken.trim() != prefs.echoHubToken ||
        ntfyTopic.trim() != prefs.ntfyTopic ||
        (ntfyBaseUrl.trim().trimEnd('/').ifEmpty { EchoReminderClient.DEFAULT_NTFY_BASE_URL }) != prefs.ntfyBaseUrl

    /** Saves address and token; reconnects only if something actually changed. */
    fun applyConnection() {
        var changed = false
        if (address.isNotBlank() && address.trim() != prefs.tvIp) {
            prefs.tvIp = address
            changed = true
        }
        typedToken?.takeIf { it.trim() != prefs.hubToken }?.let {
            prefs.hubToken = it
            changed = true
        }
        typedToken = null
        if (changed) repo.resetConnection()
    }

    /** Saves Echo Show & ntfy settings and reconfigures the background listener live. */
    fun applyEchoSettings(showFeedback: Boolean = false): Boolean {
        val newEchoUrl = typedEchoUrl?.trim()
        if (!newEchoUrl.isNullOrEmpty() && EchoReminderClient.normalizeEchoUrl(newEchoUrl).isEmpty()) {
            if (showFeedback) echoFeedback = Feedback(false, "Ungültige Echo-Show-Adresse.")
            return false
        }
        val cleanBaseInput = ntfyBaseUrl.trim()
        if (cleanBaseInput.isNotEmpty() && normalizedNtfyBaseInput.isEmpty()) {
            if (showFeedback) echoFeedback = Feedback(false, "Ungültige ntfy-Server-URL.")
            return false
        }
        val savedBase = normalizedNtfyBaseInput.ifEmpty { EchoReminderClient.DEFAULT_NTFY_BASE_URL }
        val topicChanged = ntfyTopic.trim() != prefs.ntfyTopic || savedBase != prefs.ntfyBaseUrl
        if (newEchoUrl != null) prefs.echoHubUrl = newEchoUrl
        typedEchoUrl = null
        prefs.echoHubToken = echoToken
        prefs.ntfyTopic = ntfyTopic
        prefs.ntfyBaseUrl = savedBase
        ntfyBaseUrl = savedBase
        if (topicChanged) prefs.lastNtfyEventId = ""
        TvPresenceService.sync(context, repo)
        if (showFeedback) echoFeedback = Feedback(true, "Erinnerungs-Einstellungen gespeichert.")
        return true
    }

    fun setLive(enabled: Boolean) {
        live = enabled
        prefs.liveNotificationEnabled = enabled
        TvPresenceService.sync(context, repo)
    }

    fun setReminders(enabled: Boolean) {
        remindersEnabled = enabled
        prefs.remindersEnabled = enabled
        TvPresenceService.sync(context, repo)
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (pendingLivePermission) {
            setLive(granted)
        } else {
            setReminders(granted)
        }
        notificationsBlocked = !granted
    }

    // Leaving with edited but not applied values used to drop them silently.
    val leave = {
        if (dirty) applyConnection()
        if (echoDirty) applyEchoSettings(showFeedback = false)
        onBack()
    }
    BackHandler(onBack = leave)

    LifecycleResumeEffect(Unit) {
        AppUpdater.onResume(context)
        onPauseOrDispose { }
    }

    SettingsContent(
        connection = state.connection,
        connectedTo = prefs.baseUrl.removePrefix("http://"),
        address = address,
        onAddress = { address = it; connectionFeedback = null },
        token = typedToken ?: prefs.hubToken,
        onToken = { typedToken = it; connectionFeedback = null },
        dirty = dirty,
        onApply = { applyConnection(); connectionFeedback = null },
        searching = searching,
        onSearch = {
            searching = true
            connectionFeedback = null
            scope.launch {
                val found = repo.discoverHub()
                searching = false
                if (found != null) {
                    address = found
                    applyConnection()
                    connectionFeedback = Feedback(true, "Hub gefunden: $found")
                } else {
                    connectionFeedback = Feedback(false, "Kein Hub im WLAN gefunden. Ist der Fernseher an?")
                }
            }
        },
        connectionFeedback = connectionFeedback,
        mac = mac,
        onMac = { mac = it; prefs.tvMac = it },
        haptics = haptics,
        onHaptics = { haptics = it; prefs.hapticFeedbackEnabled = it },
        hwVolume = hwVolume,
        onHwVolume = { hwVolume = it; prefs.hardwareVolumeEnabled = it },
        live = live,
        onLive = { enabled ->
            if (enabled && !notificationsAllowed()) {
                pendingLivePermission = true
                @SuppressLint("InlinedApi")
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                if (enabled) notificationsBlocked = false
                setLive(enabled)
            }
        },
        remindersEnabled = remindersEnabled,
        onRemindersEnabled = { enabled ->
            if (enabled && !notificationsAllowed()) {
                pendingLivePermission = false
                @SuppressLint("InlinedApi")
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                if (enabled) notificationsBlocked = false
                setReminders(enabled)
            }
        },
        echoUrl = typedEchoUrl ?: prefs.echoHubUrl,
        onEchoUrl = { typedEchoUrl = it; echoFeedback = null },
        echoToken = echoToken,
        onEchoToken = { echoToken = it; echoFeedback = null },
        ntfyTopic = ntfyTopic,
        onNtfyTopic = { ntfyTopic = it; echoFeedback = null },
        ntfyBaseUrl = ntfyBaseUrl,
        onNtfyBaseUrl = { ntfyBaseUrl = it; echoFeedback = null },
        echoDirty = echoDirty,
        onApplyEcho = { applyEchoSettings(showFeedback = true) },
        echoSearching = echoSearching,
        onSearchEcho = {
            echoSearching = true
            echoFeedback = null
            scope.launch {
                val found = repo.discoverEchoHub()
                echoSearching = false
                if (found != null) {
                    typedEchoUrl = null
                    prefs.echoHubUrl = found
                    TvPresenceService.sync(context, repo)
                    echoFeedback = Feedback(true, "Echo Show gefunden: $found")
                } else {
                    echoFeedback = Feedback(false, "Kein Echo Show Hub (Port 8765) im WLAN gefunden.")
                }
            }
        },
        echoFeedback = echoFeedback,
        notificationsBlocked = notificationsBlocked,
        onOpenNotificationSettings = {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        },
        slots = slots,
        onSlot = { index, picked ->
            prefs.setWidgetSlot(index, picked)
            slots = prefs.widgetSlots()
            TvRemoteWidgetProvider.refreshAll(context)
        },
        onResetPairing = {
            prefs.ssapClientKey = ""
            pairingFeedback = Feedback(true, "Kopplung zurückgesetzt. Der Fernseher fragt beim nächsten Mal neu.")
        },
        pairingFeedback = pairingFeedback,
        version = "${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}",
        widgetDevices = widgetDevices,
        favorites = favorites,
        onFavorite = { id, on ->
            favorites = if (on) favorites + id else favorites - id
            widgetPrefs.favorites = favorites
            SmartHomeWidgetProvider.notifyChanged(context)
        },
        update = update,
        onCheckUpdate = AppUpdater::startCheck,
        onInstallUpdate = { info -> AppUpdater.startInstall(context, info) },
        onAllowInstalls = {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        },
        onOpenDownload = {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdater.APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        },
        onBack = leave,
        modifier = modifier,
    )
}

@Composable
fun SettingsContent(
    connection: Connection,
    connectedTo: String,
    address: String,
    onAddress: (String) -> Unit,
    token: String,
    onToken: (String) -> Unit,
    dirty: Boolean,
    onApply: () -> Unit,
    searching: Boolean,
    onSearch: () -> Unit,
    connectionFeedback: Feedback?,
    mac: String,
    onMac: (String) -> Unit,
    haptics: Boolean,
    onHaptics: (Boolean) -> Unit,
    hwVolume: Boolean,
    onHwVolume: (Boolean) -> Unit,
    live: Boolean,
    onLive: (Boolean) -> Unit,
    notificationsBlocked: Boolean,
    onOpenNotificationSettings: () -> Unit,
    slots: List<TvAction>,
    onSlot: (Int, TvAction) -> Unit,
    onResetPairing: () -> Unit,
    pairingFeedback: Feedback?,
    version: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    widgetDevices: List<SmartDevice> = emptyList(),
    favorites: List<String> = emptyList(),
    onFavorite: (String, Boolean) -> Unit = { _, _ -> },
    update: UpdateState = UpdateState.Idle,
    onCheckUpdate: () -> Unit = {},
    onInstallUpdate: (UpdateInfo) -> Unit = {},
    onAllowInstalls: () -> Unit = {},
    onOpenDownload: () -> Unit = {},
    remindersEnabled: Boolean = true,
    onRemindersEnabled: (Boolean) -> Unit = {},
    echoUrl: String = "",
    onEchoUrl: (String) -> Unit = {},
    echoToken: String = "",
    onEchoToken: (String) -> Unit = {},
    ntfyTopic: String = "",
    onNtfyTopic: (String) -> Unit = {},
    ntfyBaseUrl: String = EchoReminderClient.DEFAULT_NTFY_BASE_URL,
    onNtfyBaseUrl: (String) -> Unit = {},
    echoDirty: Boolean = false,
    onApplyEcho: () -> Unit = {},
    echoSearching: Boolean = false,
    onSearchEcho: () -> Unit = {},
    echoFeedback: Feedback? = null,
) {
    Column(
        modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .widthIn(max = Spacing.ContentMaxWidth)
                .padding(horizontal = Spacing.Gutter)
                .padding(bottom = Spacing.xxl),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = Spacing.s)) {
                RoundButton(
                    Icons.AutoMirrored.Rounded.ArrowBack, "Zurück",
                    size = 44.dp, iconSize = 22.dp, container = Color.Transparent, onClick = onBack,
                )
                Spacer(Modifier.width(Spacing.xs))
                Text("Einstellungen", style = MaterialTheme.typography.headlineMedium)
            }
            Spacer(Modifier.height(Spacing.m))

            SectionLabel("Hub")
            Group {
                val (dot, label) = when (connection) {
                    Connection.ONLINE -> StatusOn to "Verbunden mit $connectedTo"
                    Connection.UNAUTHORIZED -> StatusWarn to "Hub erreichbar, Token fehlt oder ist falsch"
                    Connection.CONNECTING -> TextTertiary to "Verbinde …"
                    Connection.OFFLINE -> StatusOff to "Nicht verbunden"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                ) {
                    StatusDot(dot, pulsing = connection == Connection.CONNECTING)
                    Spacer(Modifier.width(10.dp))
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
                Spacer(Modifier.height(Spacing.l))
                Field("Hub-Adresse (IP oder IP:Port)", address, KeyboardType.Uri, onChange = onAddress)
                Spacer(Modifier.height(Spacing.s + 2.dp))
                Field("Token (nur falls auf dem Hub gesetzt)", token, KeyboardType.Password, secret = true, onChange = onToken)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Kennt der Echo Show den Token, holt ihn die App von dort, sobald unter „Zuhause“ der Code eingegeben ist.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
                Spacer(Modifier.height(Spacing.m))
                ButtonRow {
                    PrimaryButton("Übernehmen", enabled = dirty, onClick = onApply)
                    SecondaryButton(
                        if (searching) "Suche …" else "Im WLAN suchen",
                        icon = if (searching) null else Icons.Rounded.Search,
                        enabled = !searching,
                        onClick = onSearch,
                    )
                }
                FeedbackLine(connectionFeedback)
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Fernseher")
            Group {
                Field("MAC-Adresse zum Einschalten (Wake-on-LAN)", mac, KeyboardType.Ascii, onChange = onMac)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Wird automatisch vom Hub übernommen, sobald der Fernseher einmal erreichbar war.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Bedienung")
            Group {
                Toggle("Haptisches Feedback", "Fühlbare Rasterung beim Wischen und Tippen", haptics, onHaptics)
                Divider()
                Toggle("Lautstärketasten steuern den Fernseher", "Solange die App oder die Mini-Fernbedienung offen ist", hwVolume, onHwVolume)
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Sperrbildschirm")
            Group {
                Toggle(
                    "Live-Steuerung",
                    "Steuerung im Sperrbildschirm und in der Now Bar; die Medienlautstärke regelt den Fernseher. Prüft den Fernseher nur im WLAN.",
                    live && !notificationsBlocked,
                    onLive,
                )
                if (notificationsBlocked) {
                    Spacer(Modifier.height(Spacing.m))
                    InlineNotice(
                        "Ohne Benachrichtigungen geht die Live-Steuerung nicht. Erlaube sie in den Android-Einstellungen.",
                        icon = Icons.Rounded.NotificationsOff,
                        tint = StatusWarn,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(Spacing.s))
                    SecondaryButton("Benachrichtigungen erlauben", onClick = onOpenNotificationSettings)
                }
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Echo Show & Erinnerungen")
            Group {
                Toggle(
                    "Erinnerungen aktiv",
                    "Empfängt Erinnerungen im WLAN (Port 8765, dafür unter „Zuhause“ den Code eingeben) und weltweit über ntfy. " +
                        "Bei gesetztem Topic oder Server läuft der Hintergrunddienst automatisch.",
                    remindersEnabled && !notificationsBlocked,
                    onRemindersEnabled,
                )
                Spacer(Modifier.height(Spacing.l))
                Field("Echo Show IP oder URL (Standard-Port 8765)", echoUrl, KeyboardType.Uri, onChange = onEchoUrl)
                Spacer(Modifier.height(Spacing.s + 2.dp))
                Field("Echo-Token (optional)", echoToken, KeyboardType.Password, secret = true, onChange = onEchoToken)
                Spacer(Modifier.height(Spacing.m))
                ButtonRow {
                    PrimaryButton("Übernehmen", enabled = echoDirty, onClick = onApplyEcho)
                    SecondaryButton(
                        if (echoSearching) "Suche …" else "Suchen",
                        icon = if (echoSearching) null else Icons.Rounded.Search,
                        enabled = !echoSearching,
                        onClick = onSearchEcho,
                    )
                }
                FeedbackLine(echoFeedback)
                Divider()
                Field("ntfy-Topic (für Push weltweit)", ntfyTopic, KeyboardType.Ascii, onChange = onNtfyTopic)
                Spacer(Modifier.height(Spacing.s + 2.dp))
                Field("ntfy-Server URL", ntfyBaseUrl, KeyboardType.Uri, onChange = onNtfyBaseUrl)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Standard-Server: https://ntfy.sh. Für Push unterwegs bitte ein langes, geheimes Topic verwenden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Widget (2×2)")
            Group {
                slots.forEachIndexed { index, action ->
                    if (index > 0) Divider()
                    SlotPicker("Taste ${index + 1}", action) { onSlot(index, it) }
                }
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Smart-Home-Widget (2×2)")
            Group {
                if (widgetDevices.isEmpty()) {
                    Text(
                        "Öffne einmal den Bereich Smart Home, dann kannst du hier Geräte fürs Widget auswählen.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                } else {
                    Text(
                        if (favorites.isEmpty()) "Keine Auswahl: das Widget zeigt alle Geräte."
                        else "Das Widget zeigt nur die gewählten Geräte, in dieser Reihenfolge.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextTertiary,
                    )
                    Spacer(Modifier.height(Spacing.s))
                    widgetDevices.forEachIndexed { i, d ->
                        if (i > 0) Divider()
                        val pos = favorites.indexOf(d.id)
                        Toggle(
                            if (pos >= 0) "${pos + 1}. ${d.name}" else d.name,
                            listOfNotNull(d.room.ifBlank { null }, if (d.isPlug) "Steckdose" else "Lampe").joinToString(" · "),
                            pos >= 0,
                        ) { onFavorite(d.id, it) }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("Mauszeiger")
            Group {
                Text("Beim ersten Verbinden fragt der Fernseher einmal nach Erlaubnis.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                Spacer(Modifier.height(Spacing.m))
                SecondaryButton("Kopplung zurücksetzen", onClick = onResetPairing)
                FeedbackLine(pairingFeedback)
            }

            Spacer(Modifier.height(Spacing.xl))
            SectionLabel("App")
            Group { UpdateSection(version, update, onCheckUpdate, onInstallUpdate, onAllowInstalls, onOpenDownload) }
        }
    }
}

/** Installed version, update check and install (see [AppUpdater]). */
@Composable
internal fun UpdateSection(
    version: String,
    update: UpdateState,
    onCheck: () -> Unit,
    onInstall: (UpdateInfo) -> Unit,
    onAllowInstalls: () -> Unit,
    onOpenDownload: () -> Unit,
) {
    Text(version, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
    Spacer(Modifier.height(Spacing.xs))
    val (line, color) = when (update) {
        UpdateState.Idle -> "Updates kommen von GitHub (aktueller Stand von main)." to TextTertiary
        UpdateState.Checking -> "Suche nach Updates …" to TextSecondary
        UpdateState.UpToDate -> "Du hast die neueste Version." to StatusOn
        is UpdateState.Available -> "Version ${update.info.versionName} ist verfügbar." to Accent
        is UpdateState.Downloading -> "Lade ${update.info.versionName} … ${(update.progress * 100).toInt()} %" to TextSecondary
        is UpdateState.Installing -> "Bestätige die Installation im Android-Dialog." to TextSecondary
        is UpdateState.NeedsPermission -> "Android erlaubt LG Remote noch nicht, Updates zu installieren. Tippe auf „Erlauben“, schalte den Schalter ein und geh zurück – dann geht es von selbst weiter. " +
            "Ist der Schalter ausgegraut, schalte bei Samsung kurz die „Automatische Sperre“ aus." to StatusWarn
        is UpdateState.Failed -> update.message to StatusOff
    }
    Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (update is UpdateState.Downloading) {
        Spacer(Modifier.height(Spacing.s))
        LinearProgressIndicator(
            progress = { update.progress },
            modifier = Modifier.fillMaxWidth(),
            color = Accent,
            trackColor = Hairline,
        )
    }
    Spacer(Modifier.height(Spacing.m))
    val target = update.target
    ButtonRow {
        if (update is UpdateState.NeedsPermission) {
            PrimaryButton("Erlauben", onClick = onAllowInstalls)
        } else if (target != null && (update is UpdateState.Available || update is UpdateState.Failed)) {
            PrimaryButton("Installieren", icon = Icons.Rounded.SystemUpdate, onClick = { onInstall(target) })
        }
        if (target != null && (update is UpdateState.NeedsPermission || update is UpdateState.Failed)) {
            // Way out when this app may not install: the browser has its own permission.
            SecondaryButton("Im Browser laden", onClick = onOpenDownload)
        }
        if (update !is UpdateState.NeedsPermission) {
            val busy = update is UpdateState.Checking || update is UpdateState.Downloading || update is UpdateState.Installing
            SecondaryButton(
                if (update is UpdateState.Checking) "Suche …" else "Nach Updates suchen",
                icon = if (busy) null else Icons.Rounded.Refresh,
                enabled = !busy,
                onClick = onCheck,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) { content() }
}

@Composable
private fun FeedbackLine(feedback: Feedback?) {
    if (feedback == null) return
    Spacer(Modifier.height(Spacing.s + 2.dp))
    Text(
        feedback.text,
        style = MaterialTheme.typography.bodySmall,
        color = if (feedback.ok) StatusOn else StatusOff,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().card().padding(18.dp), content = content)
}

@Composable
private fun Divider() {
    HorizontalDivider(color = Hairline, modifier = Modifier.padding(vertical = Spacing.m))
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType, secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        shape = Shape.Control,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done),
        colors = fieldColors(filled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressable(role = Role.Switch, pressedScale = 0.99f) { onChange(!checked) },
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
            Spacer(Modifier.height(Spacing.xxs))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Spacer(Modifier.width(Spacing.m))
        // The row handles the click (and is the TalkBack switch); the Switch is the visual.
        Switch(checked = checked, onCheckedChange = null, colors = switchColors())
    }
}

@Composable
private fun SlotPicker(label: String, current: TvAction, onPick: (TvAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .pressable(pressedScale = 0.99f, onClickLabel = "Belegung ändern") { open = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.weight(1f))
            Text(current.shortLabel, style = MaterialTheme.typography.bodyMedium, color = Accent)
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = Accent)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Surface1, shape = Shape.Control) {
            TvAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label, color = if (action == current) Accent else TextPrimary) },
                    onClick = {
                        open = false
                        onPick(action)
                    },
                )
            }
        }
    }
}
