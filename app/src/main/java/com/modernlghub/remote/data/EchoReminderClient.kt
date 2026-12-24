package com.modernlghub.remote.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/** Reminder delivered by the Echo Show Reminder Hub (LAN) or ntfy (worldwide SSE). */
data class EchoReminder(
    val id: String,
    val title: String,
    val details: String,
    val createdAt: Long,
    val source: String,
)

/**
 * Client for:
 * 1. Echo Show Reminder Hub on the LAN (port 8765):
 *    - Discovery: `GET /api/info` (body contains `"Gemini Show"`)
 *    - Poll: `GET /api/reminders`
 *    - Ack: `POST /api/reminders/ack` with `{"ids": [...]}`
 *    - Status and live camera: `GET /api/status`, `GET /api/camera/live` (MJPEG), both need the
 *      code shown on the Echo Show (`X-Echo-Code`) or the token
 *    - Timers and alarms: `POST /api/timers`, `DELETE /api/timers?id=`, same code; both answer with the new status
 *    - Password of the TV: `GET /api/tv`, same code
 *    - Optional auth header: `X-Echo-Token`
 *    - With the first answer to the code the Echo Show also tells its key (`X-Echo-Key`, kept by [onKey]). From then on
 *      code and token go only to a device that proves that it knows this key ([Proof]), and nobody else is listened to.
 *    - Always sends `Connection: close`.
 * 2. Worldwide `ntfy` SSE stream (`GET <ntfyBaseUrl>/<ntfyTopic>/sse[?since=<lastEventId>]`).
 *
 * Uses standard TLS trust anchors only (never TrustAll).
 */
class EchoReminderClient(
    private val baseUrl: () -> String,
    private val token: () -> String = { "" },
    private val pairCode: () -> String = { "" },
    private val key: () -> String = { "" },
    private val onKey: (String) -> Unit = {},
    private val socketFactoryFor: (host: String) -> SocketFactory? = { null },
    network: () -> Any? = { null },
) {
    private val proof = Proof("echo-show", PATH_INFO, network)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** Dedicated LAN HTTP client: sends Connection: close and, but not to a stranger, code and optional X-Echo-Token. */
    private val lanClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(2, 15, TimeUnit.SECONDS))
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(5000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            val request = chain.request().newBuilder().header("Connection", "close")
            if (chain.request().url.encodedPath == PATH_INFO) return@addInterceptor chain.proceed(request.build())
            val known = key()
            if (known.isNotEmpty() && !proof.isGiven(chain, known)) return@addInterceptor strangerRefusal(chain.request())
            request.secret(TOKEN_HEADER, token().trim()).secret(CODE_HEADER, pairCode().trim())
            val response = chain.proceed(request.build())
            if (known.isEmpty() && hasSecret()) response.header(KEY_HEADER)?.takeIf(KEY::matches)?.let(onKey)
            response
        }
        .build()

    private fun hasSecret() = token().isNotBlank() || pairCode().isNotBlank()

    /** Same as if the code was wrong. That is the other reason: a new code on the Echo Show comes with a new key. */
    private fun strangerRefusal(request: Request): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(401).message("").body("".toResponseBody()).build()

    /** Dedicated SSE client with infinite read timeout and standard system TLS trust anchors. */
    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val boundClients = ConcurrentHashMap<SocketFactory, OkHttpClient>()
    private val unboundHosts = ConcurrentHashMap.newKeySet<String>()

    private fun boundClientFor(host: String): OkHttpClient? {
        if (host in unboundHosts) return null
        val factory = runCatching { socketFactoryFor(host) }.getOrNull() ?: return null
        return boundClients.getOrPut(factory) { lanClient.newBuilder().socketFactory(factory).build() }
    }

    private fun isConnectFailure(e: IOException): Boolean =
        e is java.net.ConnectException || e is java.net.NoRouteToHostException ||
            (e is java.net.SocketException && e !is javax.net.ssl.SSLException) ||
            (e is java.net.SocketTimeoutException && e.message.orEmpty().contains("connect", ignoreCase = true))

    private suspend fun executeLan(
        url: String,
        timeoutMs: Long,
        method: Request.Builder.() -> Request.Builder,
    ): Pair<Int, String>? {
        val request = runCatching { Request.Builder().url(url).method().build() }.getOrNull() ?: return null
        val host = request.url.host
        val bound = boundClientFor(host)
        val first = runCall(bound ?: lanClient, request, timeoutMs)
        if (bound != null && first is LanAttempt.ConnectFailed) {
            unboundHosts.add(host)
            proof.forget() // somebody else may answer there
            return (runCall(lanClient, request, timeoutMs) as? LanAttempt.Done)?.response
        }
        return (first as? LanAttempt.Done)?.response
    }

    private sealed interface LanAttempt {
        data class Done(val response: Pair<Int, String>?) : LanAttempt
        data object ConnectFailed : LanAttempt
    }

    private suspend fun runCall(client: OkHttpClient, request: Request, timeoutMs: Long): LanAttempt {
        val call = runCatching { client.newCall(request) }.getOrNull() ?: return LanAttempt.Done(null)
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resume(if (isConnectFailure(e)) LanAttempt.ConnectFailed else LanAttempt.Done(null))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { resp -> resp.code to resp.body?.string().orEmpty() }
                    }.getOrNull()
                    cont.resume(LanAttempt.Done(result))
                }
            })
        }
    }

    /** Probes `GET <base>/api/info` and returns true when it identifies as Gemini Show. */
    suspend fun probeInfo(base: String = baseUrl(), timeoutMs: Long = DISCOVERY_TIMEOUT_MS): Boolean {
        val normalized = normalizeEchoUrl(base)
        if (normalized.isEmpty()) return false
        val (code, body) = executeLan(normalized + PATH_INFO, timeoutMs) { get() } ?: return false
        return code in 200..299 && isEchoHubInfo(body)
    }

    /** How the Echo Show is doing. */
    suspend fun fetchStatus(): EchoReply = askForStatus(PATH_STATUS)

    /** Sets or deletes a timer or alarm. Answers with the status after it. */
    suspend fun changeTimers(change: TimerChange): EchoReply {
        fun set(body: JSONObject, label: String) = body.put("label", label).toString().toRequestBody(jsonMedia)
        return when (change) {
            is TimerChange.Alarm -> askForStatus(PATH_TIMERS) {
                post(set(JSONObject().put("hour", change.hour).put("minute", change.minute), change.label))
            }
            is TimerChange.Countdown -> askForStatus(PATH_TIMERS) {
                post(set(JSONObject().put("seconds", change.minutes * 60), change.label))
            }
            is TimerChange.Delete -> askForStatus("$PATH_TIMERS?id=${change.id}") { delete() }
        }
    }

    private suspend fun askForStatus(path: String, method: Request.Builder.() -> Request.Builder = { get() }): EchoReply {
        var status: EchoStatus? = null
        val refused = openEcho(path, readTimeoutMs = 5_000, method) { response ->
            status = EchoStatus.parse(response.body?.string().orEmpty())
        }
        return refused ?: status?.let(EchoReply::Ok) ?: EchoReply.Offline
    }

    /** The password of the TV, so nobody has to type it here. Null if there is none or the Echo Show does not tell. */
    suspend fun fetchTvPassword(): String? {
        if (!hasSecret()) return null
        var password: String? = null
        openEcho(PATH_TV, readTimeoutMs = 5_000) { password = parseObjectOrNull(it.body?.string().orEmpty())?.str("password") }
        return password?.takeIf { it.isNotBlank() }
    }

    /**
     * Plays the live camera until the coroutine is cancelled or the Echo Show ends it. [onFrame] gets
     * each JPEG and its clockwise rotation on a network thread. Returns why it ended.
     */
    suspend fun streamCamera(onFrame: (jpeg: ByteArray, rotation: Int) -> Unit): EchoReply? =
        openEcho(PATH_CAMERA, readTimeoutMs = 12_000) { response ->
            val rotation = response.header("X-Rotation")?.toIntOrNull() ?: 0
            val source = response.body?.source() ?: return@openEcho
            while (true) onFrame(Mjpeg.next(source) ?: break, rotation)
        }

    /**
     * Request to the Echo Show (GET unless [method] says otherwise) with time limits that also fit a VPN over mobile data. [read] consumes a
     * successful answer; the call is aborted at once when the coroutine is cancelled.
     * Returns null after a successful answer, else why there was none.
     */
    private suspend fun openEcho(
        path: String,
        readTimeoutMs: Long,
        method: Request.Builder.() -> Request.Builder = { get() },
        read: (Response) -> Unit,
    ): EchoReply? {
        val request = runCatching { Request.Builder().url(normalizeEchoUrl(baseUrl()) + path).method().build() }.getOrNull()
            ?: return EchoReply.Offline
        val host = request.url.host
        val bound = boundClientFor(host)
        val first = openWith(bound ?: lanClient, request, readTimeoutMs, read)
        if (bound == null || first !== CONNECT_FAILED) return first.orOffline()
        unboundHosts.add(host)
        proof.forget()
        // The connection may also have broken after the request arrived, and a second try would set the timer twice
        if (request.method != "GET") return EchoReply.Offline
        return openWith(lanClient, request, readTimeoutMs, read).orOffline()
    }

    private fun EchoReply?.orOffline() = if (this === CONNECT_FAILED) EchoReply.Offline else this

    private suspend fun openWith(client: OkHttpClient, request: Request, readTimeoutMs: Long, read: (Response) -> Unit): EchoReply? {
        val call = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .build().newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) =
                    cont.resume(if (isConnectFailure(e)) CONNECT_FAILED else EchoReply.Offline)

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { if (it.isSuccessful) { read(it); null } else EchoReply.refused(it.code, it.body?.string().orEmpty()) }
                    }.getOrDefault(EchoReply.Offline)
                    cont.resume(result)
                }
            })
        }
    }

    /** Polls `GET /api/reminders`. Returns null on unreachable/error, or parsed list on HTTP 2xx. */
    suspend fun fetchReminders(base: String = baseUrl(), timeoutMs: Long = TIMEOUT_DEFAULT_MS): List<EchoReminder>? {
        val normalized = normalizeEchoUrl(base)
        if (normalized.isEmpty()) return null
        val (code, body) = executeLan(normalized + PATH_REMINDERS, timeoutMs) { get() } ?: return null
        if (code !in 200..299) return null
        return parseRemindersJson(body)
    }

    /** Sends `POST /api/reminders/ack` with `{"ids": [...]}`. Returns true when hub confirms `ok: true`. */
    suspend fun ackReminders(ids: List<String>, base: String = baseUrl(), timeoutMs: Long = TIMEOUT_DEFAULT_MS): Boolean {
        val cleanIds = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanIds.isEmpty()) return true
        val normalized = normalizeEchoUrl(base)
        if (normalized.isEmpty()) return false
        val payload = JSONObject().put("ids", JSONArray(cleanIds))
        val (code, body) = executeLan(normalized + PATH_REMINDERS_ACK, timeoutMs) {
            post(payload.toString().toRequestBody(jsonMedia))
        } ?: return false
        if (code !in 200..299) return false
        val obj = parseObjectOrNull(body) ?: return false
        return obj.bool("ok", false)
    }

    /** Fetches pending reminders, delivers each to [onReminder], and acknowledges only delivered IDs. */
    suspend fun fetchAndAckReminders(
        base: String = baseUrl(),
        onReminder: (EchoReminder) -> Boolean,
    ): List<EchoReminder> {
        val reminders = fetchReminders(base) ?: return emptyList()
        if (reminders.isEmpty()) return emptyList()
        val ackIds = reminders.filter { onReminder(it) }.map { it.id }
        if (ackIds.isNotEmpty()) ackReminders(ackIds, base)
        return reminders
    }

    /**
     * Scans the local /24 network(s) for an Echo Show Reminder Hub on port 8765.
     * Returns normalized `http://<ip>:8765` or null if none was found.
     */
    suspend fun discoverEchoHub(local: List<LanAddress>, preferred: String? = null): String? = withContext(Dispatchers.IO) {
        val preferredHost = preferred?.trim()?.let {
            if (Ipv4.parse(it) != null) it else HubApi.hostOf(normalizeEchoUrl(it))
        }.orEmpty()
        suspend fun probe(host: String) = probeInfo("http://$host:$DEFAULT_PORT", DISCOVERY_TIMEOUT_MS)

        if (Ipv4.parse(preferredHost) != null && local.any { it.contains(preferredHost) } && probe(preferredHost)) {
            return@withContext "http://$preferredHost:$DEFAULT_PORT"
        }
        val candidates = Ipv4.scanCandidates(local, preferred = null) - preferredHost
        if (candidates.isEmpty()) return@withContext null
        coroutineScope {
            val found = CompletableDeferred<String?>()
            val gate = Semaphore(DISCOVERY_PARALLELISM)
            val probes = candidates.map { host ->
                launch {
                    gate.withPermit {
                        if (!found.isCompleted && probe(host)) {
                            found.complete("http://$host:$DEFAULT_PORT")
                        }
                    }
                }
            }
            launch {
                probes.joinAll()
                found.complete(null)
            }
            found.await().also { coroutineContext.cancelChildren() }
        }
    }

    /**
     * Runs the worldwide `ntfy` SSE listener with exponential backoff (2 s -> 60 s)
     * until cancelled or [topic] becomes blank.
     */
    suspend fun runNtfyStream(
        ntfyBaseUrl: () -> String,
        topic: () -> String,
        getLastEventId: () -> String,
        setLastEventId: (String) -> Unit,
        onReminder: (EchoReminder) -> Unit,
    ) {
        var backoffMs = BACKOFF_INITIAL_MS
        while (currentCoroutineContext().isActive) {
            val currentTopic = topic().trim()
            if (currentTopic.isEmpty()) return
            val url = buildNtfySseUrl(ntfyBaseUrl(), currentTopic, getLastEventId())
            if (url == null) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                continue
            }
            val healthy = try {
                streamOnce(url, setLastEventId, onReminder)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!currentCoroutineContext().isActive || topic().trim().isEmpty()) return
            if (healthy) {
                backoffMs = BACKOFF_INITIAL_MS
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
        }
    }

    private suspend fun streamOnce(
        url: String,
        setLastEventId: (String) -> Unit,
        onReminder: (EchoReminder) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .get()
            .build()
        val call = sseClient.newCall(request)
        val completion = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val source = response.body?.source() ?: return@withContext false
                var healthy = false
                var sseEvent = ""
                while (currentCoroutineContext().isActive) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.isEmpty() -> sseEvent = ""
                        line.startsWith(":") -> healthy = true
                        line.startsWith("event:") -> sseEvent = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            val rawObj = parseObjectOrNull(data) ?: continue
                            val jsonEvent = rawObj.str("event")
                            if (jsonEvent == "open" || jsonEvent == "keepalive") {
                                healthy = true
                                continue
                            }
                            if (sseEvent.isNotEmpty() && sseEvent != "message") continue
                            val parsed = parseNtfySseLine(data) ?: continue
                            healthy = true
                            val (reminder, eventId) = parsed
                            if (eventId.isNotEmpty()) setLastEventId(eventId)
                            onReminder(reminder)
                        }
                    }
                }
                healthy
            }
        } finally {
            completion.dispose()
            call.cancel()
        }
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val DEFAULT_NTFY_BASE_URL = "https://ntfy.sh"
        const val TOKEN_HEADER = "X-Echo-Token"
        const val CODE_HEADER = "X-Echo-Code"
        const val PATH_STATUS = "/api/status"
        const val PATH_CAMERA = "/api/camera/live"
        const val PATH_TIMERS = "/api/timers"
        const val PATH_TV = "/api/tv"
        const val KEY_HEADER = "X-Echo-Key"
        private val KEY = Regex("[0-9a-f]{64}")
        /** Internal marker: worth another try over the default route. Never leaves this class. */
        private val CONNECT_FAILED = EchoReply.Refused("")
        const val PATH_INFO = "/api/info"
        const val PATH_REMINDERS = "/api/reminders"
        const val PATH_REMINDERS_ACK = "/api/reminders/ack"
        const val INFO_MARKER = "Gemini Show"
        const val TIMEOUT_DEFAULT_MS = 4_000L
        const val DISCOVERY_TIMEOUT_MS = 900L
        const val DISCOVERY_PARALLELISM = 48
        const val BACKOFF_INITIAL_MS = 2_000L
        const val BACKOFF_MAX_MS = 60_000L
        const val POLL_INTERVAL_MS = 5_000L

        fun isEchoHubInfo(body: String): Boolean = body.contains(INFO_MARKER, ignoreCase = true)

        /**
         * Normalizes an Echo Show Reminder Hub address to `scheme://host:port` (default port 8765).
         * Returns `""` for blank or malformed inputs.
         */
        fun normalizeEchoUrl(input: String): String {
            var s = input.trim()
            if (s.isEmpty() || s.any { it.isWhitespace() }) return ""
            val lower = s.lowercase()
            s = when {
                lower.startsWith("http://") || lower.startsWith("https://") -> s
                "://" in s -> return ""
                else -> "http://$s"
            }
            val scheme = s.substringBefore("://").lowercase()
            val hostPort = s.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
            if (hostPort.isEmpty()) return ""
            val hasPort = if (hostPort.startsWith("[")) {
                hostPort.substringAfter(']', "").startsWith(":")
            } else {
                ':' in hostPort
            }
            val candidate = if (hasPort) "$scheme://$hostPort" else "$scheme://$hostPort:$DEFAULT_PORT"
            return candidate.toHttpUrlOrNull()?.let { candidate } ?: ""
        }

        /**
         * Normalizes an `ntfy` server URL, defaulting to [DEFAULT_NTFY_BASE_URL] when blank,
         * and trimming trailing slashes. Returns `""` for malformed non-blank input.
         */
        fun normalizeNtfyBaseUrl(input: String): String {
            var s = input.trim().trimEnd('/')
            if (s.isEmpty()) return DEFAULT_NTFY_BASE_URL
            if (s.any { it.isWhitespace() }) return ""
            val lower = s.lowercase()
            s = when {
                lower.startsWith("https://") || lower.startsWith("http://") -> s
                "://" in s -> return ""
                else -> "https://$s"
            }
            val parsed = s.toHttpUrlOrNull() ?: return ""
            return parsed.toString().trimEnd('/')
        }

        /** Builds `<ntfyBaseUrl>/<ntfyTopic>/sse[?since=<sinceEventId>]`, or null if invalid. */
        fun buildNtfySseUrl(baseUrl: String, topic: String, sinceEventId: String = ""): String? {
            val normalizedBase = normalizeNtfyBaseUrl(baseUrl)
            val cleanTopic = topic.trim()
            if (normalizedBase.isEmpty() || cleanTopic.isEmpty()) return null
            val builder = normalizedBase.toHttpUrlOrNull()?.newBuilder() ?: return null
            builder.addPathSegment(cleanTopic).addPathSegment("sse")
            val since = sinceEventId.trim()
            if (since.isNotEmpty()) builder.addQueryParameter("since", since)
            return builder.build().toString()
        }

        /** Parses `GET /api/reminders` payload. */
        fun parseRemindersJson(body: String): List<EchoReminder> {
            val root = parseObjectOrNull(body) ?: return emptyList()
            val arr = root.optJSONArray("reminders") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.str("id").trim()
                    if (id.isEmpty()) continue
                    add(
                        EchoReminder(
                            id = id,
                            title = obj.str("title").trim(),
                            details = obj.str("details").trim(),
                            createdAt = jsonLong(obj, "created_at"),
                            source = obj.str("source", "gemini_show").trim().ifBlank { "gemini_show" },
                        )
                    )
                }
            }
        }

        /**
         * Parses an `ntfy` SSE `data: <json>` payload.
         * Returns `null` for non-message events (`open`, `keepalive`, etc.) or malformed JSON.
         * Deduplication ID prefers the first tag starting with `"rid:"`, falling back to `id`.
         */
        fun parseNtfySseLine(dataJson: String): Pair<EchoReminder, String>? {
            val obj = parseObjectOrNull(dataJson) ?: return null
            if (obj.str("event") != "message") return null
            val eventId = obj.str("id").trim()
            val title = obj.str("title").trim()
            val details = obj.str("message").trim()
            val tags = obj.optJSONArray("tags")
            var ridTag: String? = null
            if (tags != null) {
                for (i in 0 until tags.length()) {
                    val raw = tags.opt(i)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim().orEmpty()
                    if (raw.startsWith("rid:")) {
                        val candidate = raw.removePrefix("rid:").trim()
                        if (candidate.isNotEmpty()) {
                            ridTag = candidate
                            break
                        }
                    }
                }
            }
            val dedupId = ridTag ?: eventId
            if (dedupId.isEmpty()) return null
            val timeSec = jsonLong(obj, "time")
            val createdAtMs = if (timeSec > 0L) timeSec * 1000L else 0L
            return EchoReminder(
                id = dedupId,
                title = title,
                details = details,
                createdAt = createdAtMs,
                source = "ntfy",
            ) to eventId
        }

        private fun jsonLong(obj: JSONObject, key: String): Long =
            when (val v = obj.opt(key)) {
                is Long -> v
                is Int -> v.toLong()
                is Number -> v.toDouble().takeIf { it.isFinite() }?.toLong() ?: 0L
                is String -> v.trim().toLongOrNull()
                    ?: v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
                    ?: 0L
                else -> 0L
            }
    }
}
