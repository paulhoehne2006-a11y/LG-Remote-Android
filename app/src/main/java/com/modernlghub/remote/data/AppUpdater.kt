package com.modernlghub.remote.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.modernlghub.remote.BuildConfig
import com.modernlghub.remote.system.UpdateInstallReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What the "latest" GitHub release holds (its version.json, written by CI). */
data class UpdateInfo(val versionCode: Int, val versionName: String, val size: Long = 0) {
    companion object {
        fun parse(body: String): UpdateInfo? = runCatching {
            val o = JSONObject(body)
            val code = o.optInt("versionCode", 0)
            if (code <= 0) null else UpdateInfo(code, o.optString("versionName").ifBlank { "?" }, o.optLong("size", 0))
        }.getOrNull()
    }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateState
    /** Android's install dialog is (about to be) shown. */
    data class Installing(val info: UpdateInfo) : UpdateState
    /** "Apps installieren" is not allowed for this app yet. */
    data class NeedsPermission(val info: UpdateInfo) : UpdateState
    data class Failed(val message: String, val info: UpdateInfo? = null) : UpdateState
}

/** The version this state is about, if any. */
val UpdateState.target: UpdateInfo?
    get() = when (this) {
        is UpdateState.Available -> info
        is UpdateState.Downloading -> info
        is UpdateState.Installing -> info
        is UpdateState.NeedsPermission -> info
        is UpdateState.Failed -> info
        UpdateState.Idle, UpdateState.Checking, UpdateState.UpToDate -> null
    }

/**
 * In-app update from the repository's "latest" release: checks version.json, downloads
 * LG-Remote.apk and hands it to Android's PackageInstaller (the user confirms the install).
 *
 * Talks to GitHub over the normal internet route – deliberately not through [HubApi], whose
 * sockets may be bound to the Wi-Fi network for the TV.
 */
object AppUpdater {
    private const val RELEASE_BASE = "https://github.com/paulhoehne2006-a11y/LG-Remote-Android/releases/download/latest/"
    const val VERSION_URL = RELEASE_BASE + "version.json"
    const val APK_URL = RELEASE_BASE + "LG-Remote.apk"
    /** Where the APK comes from; tests point it at a local server. */
    internal var apkUrl = APK_URL
    private const val BLOCKED_HINT = "Bei Samsung kann die „Automatische Sperre“ schuld sein: " +
        "Einstellungen → Sicherheit und Datenschutz → Automatische Sperre kurz ausschalten."
    private const val PREFS = "app_updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AWAITING_PERMISSION = "awaiting_permission"
    private const val AUTO_CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

    /** How long Android may take to report back once the user has returned from its dialog. */
    internal var dialogGraceMs = 3_000L

    // Not the screen's scope: leaving the settings must not strand a running check or download.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)   // release downloads redirect to GitHub's object storage
            .build()
    }

    /** Version check at most every few hours (app start); quiet when nothing is new or offline. */
    suspend fun autoCheck(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // Android may kill the app while the user grants the permission: offer the update again then.
        val interrupted = prefs.getBoolean(KEY_AWAITING_PERMISSION, false)
        if (!interrupted && now - prefs.getLong(KEY_LAST_CHECK, 0) < AUTO_CHECK_EVERY_MS) return
        if (_state.value !is UpdateState.Idle) return
        val info = fetchLatest() ?: return
        prefs.edit().putLong(KEY_LAST_CHECK, now).remove(KEY_AWAITING_PERMISSION).apply()
        if (isNewer(info)) _state.value = UpdateState.Available(info)
    }

    /** Manual check from the settings. */
    fun startCheck() {
        _state.value = UpdateState.Checking
        scope.launch { check() }
    }

    private suspend fun check() {
        val info = fetchLatest()
        _state.value = when {
            info == null -> UpdateState.Failed("GitHub nicht erreichbar. Bist du online?")
            isNewer(info) -> UpdateState.Available(info)
            else -> UpdateState.UpToDate
        }
    }

    fun isNewer(info: UpdateInfo, installed: Int = BuildConfig.VERSION_CODE) = info.versionCode > installed

    private suspend fun fetchLatest(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url(VERSION_URL).header("Cache-Control", "no-cache").build()).execute().use { resp ->
                if (!resp.isSuccessful) null else UpdateInfo.parse(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    /** Downloads the APK, checks it and starts the install. Progress and result go to [state]. */
    fun startInstall(context: Context, info: UpdateInfo) {
        val app = context.applicationContext
        val before = _state.value
        if (before is UpdateState.Downloading) return
        if (!canInstall(app)) {
            setAwaitingPermission(app, true)
            _state.value = UpdateState.NeedsPermission(info)
            return
        }
        setAwaitingPermission(app, false)
        if (_state.compareAndSet(before, UpdateState.Downloading(info, 0f))) scope.launch { install(app, info) }
    }

    /**
     * The settings are visible again, possibly after one of Android's own screens: go on once the
     * permission is there, and stop waiting for an install dialog that ended without a verdict
     * (Samsung's "Automatische Sperre" can swallow it).
     */
    fun onResume(context: Context) {
        when (val current = _state.value) {
            is UpdateState.NeedsPermission -> if (canInstall(context)) startInstall(context, current.info)
            is UpdateState.Installing -> scope.launch {
                delay(dialogGraceMs)
                _state.compareAndSet(current, UpdateState.Failed("Android hat die Installation nicht abgeschlossen. $BLOCKED_HINT", current.info))
            }
            else -> Unit
        }
    }

    private fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    private fun setAwaitingPermission(context: Context, waiting: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AWAITING_PERMISSION, waiting).apply()
    }

    private suspend fun install(app: Context, info: UpdateInfo) {
        val apk = download(app, info) ?: return
        val problem = withContext(Dispatchers.IO) { verify(app, apk, info) }
        if (problem != null) {
            apk.delete()
            _state.value = UpdateState.Failed(problem, info)
            return
        }
        _state.value = UpdateState.Installing(info)
        val error = withContext(Dispatchers.IO) { runCatching { commit(app, apk) }.exceptionOrNull() }
        if (error != null) _state.value = UpdateState.Failed("Installation nicht gestartet: ${error.message ?: error.javaClass.simpleName}", info)
    }

    private suspend fun download(context: Context, info: UpdateInfo): File? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "LG-Remote.apk")
        val result = runCatching {
            http.newCall(Request.Builder().url(apkUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("leere Antwort")
                val total = body.contentLength().takeIf { it > 0 } ?: info.size
                var done = 0L
                var lastShown = 0f
                body.byteStream().use { input ->
                    target.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val p = (done.toFloat() / total).coerceIn(0f, 1f)
                                if (p - lastShown >= 0.01f) {
                                    lastShown = p
                                    _state.value = UpdateState.Downloading(info, p)
                                }
                            }
                        }
                    }
                }
                if (info.size > 0 && done != info.size) error("unvollständig ($done von ${info.size} Bytes)")
            }
        }
        result.exceptionOrNull()?.let {
            target.delete()
            _state.value = UpdateState.Failed("Download fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", info)
            return@withContext null
        }
        target
    }

    /** Null if the APK can replace this app; otherwise a message saying why not. */
    private fun verify(context: Context, apk: File, info: UpdateInfo): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = archiveInfo(pm, apk.path, flags) ?: return "Die heruntergeladene Datei ist keine gültige App."
        if (archive.packageName != context.packageName) return "Die Datei gehört zu einer anderen App (${archive.packageName})."
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) archive.longVersionCode.toInt() else @Suppress("DEPRECATION") archive.versionCode
        if (code < info.versionCode) return "Die Datei ist älter als angekündigt."
        val installed = runCatching { installedInfo(pm, context.packageName, flags) }.getOrNull() ?: return null
        if (signers(archive) != signers(installed)) {
            return "Das Update ist mit einem anderen Schlüssel signiert als die installierte App. " +
                "Deinstalliere die App einmal und installiere LG-Remote.apk von GitHub neu – danach klappen Updates direkt."
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, path: String, flags: Int): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(path, flags)
        }

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager, pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(pkg, flags)
        }

    /** SHA-256 of each signing certificate, for comparing an APK with the installed app. */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            info.signatures
        }
        val sha = MessageDigest.getInstance("SHA-256")
        return certs.orEmpty().map { sig -> sha.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("LG-Remote.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val callback = PendingIntent.getBroadcast(
                context, sessionId,
                Intent(context, UpdateInstallReceiver::class.java).setAction(UpdateInstallReceiver.ACTION_RESULT),
                // Mutable: the installer adds the status extras to this intent.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(callback.intentSender)
        }
        apk.delete()
    }

    /** Called by [UpdateInstallReceiver] with the installer's verdict. */
    internal fun onInstallResult(status: Int, message: String?) {
        val info = _state.value.target
        _state.value = when (status) {
            // On success Android replaces (and kills) this process; nothing to show.
            PackageInstaller.STATUS_SUCCESS -> UpdateState.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> info?.let { UpdateState.Available(it) } ?: UpdateState.Idle
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                UpdateState.Failed("Android lehnt das Update ab (Signatur passt nicht). Deinstalliere die App einmal und installiere sie neu.", info)
            PackageInstaller.STATUS_FAILURE_BLOCKED -> UpdateState.Failed("Android hat die Installation blockiert. $BLOCKED_HINT", info)
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateState.Failed("Nicht genug Speicherplatz für das Update.", info)
            else -> UpdateState.Failed("Installation fehlgeschlagen${message?.let { ": $it" } ?: ""}", info)
        }
    }

    @VisibleForTesting
    internal fun showForTest(state: UpdateState) { _state.value = state }

    fun dismiss() {
        if (_state.value !is UpdateState.Downloading && _state.value !is UpdateState.Installing) _state.value = UpdateState.Idle
    }
}
