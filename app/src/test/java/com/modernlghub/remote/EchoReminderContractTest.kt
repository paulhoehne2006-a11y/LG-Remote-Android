package com.modernlghub.remote

import com.modernlghub.remote.data.EchoReminderClient
import com.modernlghub.remote.data.TvPreferences
import com.modernlghub.remote.system.ReminderNotifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Contract tests for Echo Show Reminder Hub LAN HTTP (port 8765), worldwide ntfy SSE push,
 * URL normalization, and bounded cross-channel deduplication.
 */
class EchoReminderContractTest {

    @Test
    fun `parseRemindersJson parses exact GeminiShowApp payload`() {
        val payload = """
            {
              "reminders": [
                {
                  "id": "550e8400-e29b-41d4-a716-446655440000",
                  "title": "Milch kaufen",
                  "details": "2 Liter Vollmilch",
                  "created_at": 1734620000123,
                  "source": "gemini_show"
                },
                {
                  "id": "660e8400-e29b-41d4-a716-446655440001",
                  "title": "Waesche aufhaengen",
                  "details": "",
                  "created_at": 1734620005000,
                  "source": "gemini_show"
                }
              ]
            }
        """.trimIndent()

        val items = EchoReminderClient.parseRemindersJson(payload)
        assertEquals(2, items.size)
        assertEquals("550e8400-e29b-41d4-a716-446655440000", items[0].id)
        assertEquals("Milch kaufen", items[0].title)
        assertEquals("2 Liter Vollmilch", items[0].details)
        assertEquals(1734620000123L, items[0].createdAt)
        assertEquals("gemini_show", items[0].source)
        assertEquals("660e8400-e29b-41d4-a716-446655440001", items[1].id)
        assertEquals("", items[1].details)
    }

    @Test
    fun `parseRemindersJson ignores malformed payloads and missing ids`() {
        assertTrue(EchoReminderClient.parseRemindersJson("not json").isEmpty())
        assertTrue(EchoReminderClient.parseRemindersJson("{}").isEmpty())
        val missingId = """{"reminders": [{"title": "No ID"}, {"id": "", "title": "Blank ID"}]}"""
        assertTrue(EchoReminderClient.parseRemindersJson(missingId).isEmpty())
    }

    @Test
    fun `parseNtfySseLine handles message with rid tag, non-message events, and fallback id`() {
        val messageWithRid = """
            {
              "id": "ntfyEvt01",
              "time": 1734620000,
              "event": "message",
              "topic": "demo-topic-123",
              "title": "Milch kaufen",
              "message": "2 Liter Vollmilch",
              "tags": ["bell", "rid:550e8400-e29b-41d4-a716-446655440000"]
            }
        """.trimIndent()

        val parsed = EchoReminderClient.parseNtfySseLine(messageWithRid)
        assertNotNull(parsed)
        val (reminder, eventId) = parsed!!
        assertEquals("550e8400-e29b-41d4-a716-446655440000", reminder.id)
        assertEquals("Milch kaufen", reminder.title)
        assertEquals("2 Liter Vollmilch", reminder.details)
        assertEquals(1734620000000L, reminder.createdAt)
        assertEquals("ntfy", reminder.source)
        assertEquals("ntfyEvt01", eventId)

        // Fallback to ntfy id when no rid: tag exists
        val messageWithoutRid = """
            {
              "id": "ntfyEvt02",
              "time": 1734620010,
              "event": "message",
              "topic": "demo-topic-123",
              "title": "Tee ziehen lassen",
              "message": "3 Minuten",
              "tags": ["bell"]
            }
        """.trimIndent()
        val fallback = EchoReminderClient.parseNtfySseLine(messageWithoutRid)
        assertNotNull(fallback)
        assertEquals("ntfyEvt02", fallback!!.first.id)
        assertEquals("ntfyEvt02", fallback.second)

        // Non-message events must return null
        val openEvent = """{"id":"open1","time":1734620000,"event":"open","topic":"demo-topic-123"}"""
        val keepaliveEvent = """{"id":"ka1","time":1734620045,"event":"keepalive","topic":"demo-topic-123"}"""
        assertNull(EchoReminderClient.parseNtfySseLine(openEvent))
        assertNull(EchoReminderClient.parseNtfySseLine(keepaliveEvent))
        assertNull(EchoReminderClient.parseNtfySseLine("invalid json"))
    }

    @Test
    fun `normalizeEchoUrl handles ip, full urls, ipv6, and malformed values`() {
        assertEquals("http://192.168.1.20:8765", EchoReminderClient.normalizeEchoUrl("192.168.1.20"))
        assertEquals("http://192.168.1.20:8765", EchoReminderClient.normalizeEchoUrl("  192.168.1.20/api/info  "))
        assertEquals("http://192.168.1.20:9000", EchoReminderClient.normalizeEchoUrl("http://192.168.1.20:9000"))
        assertEquals("https://echo.local:8765", EchoReminderClient.normalizeEchoUrl("https://echo.local/test?a=1"))
        assertEquals("http://[fe80::1]:8765", EchoReminderClient.normalizeEchoUrl("[fe80::1]"))
        assertEquals("", EchoReminderClient.normalizeEchoUrl(""))
        assertEquals("", EchoReminderClient.normalizeEchoUrl("ftp://192.168.1.20"))
        assertEquals("", EchoReminderClient.normalizeEchoUrl("192.168.1.20 8765"))
        assertEquals("", EchoReminderClient.normalizeEchoUrl("http://"))
        assertEquals("", EchoReminderClient.normalizeEchoUrl("http://192.168.1.20:99999"))
    }

    @Test
    fun `buildNtfySseUrl trims slash and handles since parameter`() {
        assertEquals(
            "https://ntfy.sh/test-topic/sse",
            EchoReminderClient.buildNtfySseUrl("https://ntfy.sh/", "test-topic", ""),
        )
        assertEquals(
            "https://ntfy.sh/test-topic/sse?since=evt42",
            EchoReminderClient.buildNtfySseUrl("", "test-topic", "evt42"),
        )
        assertNull(EchoReminderClient.buildNtfySseUrl("https://ntfy.sh", "", "evt42"))
        assertNull(EchoReminderClient.buildNtfySseUrl("ftp://ntfy.sh", "test-topic", ""))
    }

    @Test
    fun `deduplication suppresses duplicate across LAN and ntfy and stays bounded at 200`() {
        val lanJson = """
            {"reminders":[{"id":"550e8400-e29b-41d4-a716-446655440000","title":"Test","details":"LAN","created_at":1734620000000,"source":"gemini_show"}]}
        """.trimIndent()
        val ntfyJson = """
            {"id":"ntfy99","time":1734620000,"event":"message","title":"Test","message":"Push","tags":["bell","rid:550e8400-e29b-41d4-a716-446655440000"]}
        """.trimIndent()

        val lanReminder = EchoReminderClient.parseRemindersJson(lanJson).single()
        val ntfyReminder = EchoReminderClient.parseNtfySseLine(ntfyJson)!!.first
        assertEquals(lanReminder.id, ntfyReminder.id)

        val (csvAfterLan, lanIsNew) = TvPreferences.mergeSeenReminderId("", lanReminder.id)
        assertTrue(lanIsNew)
        val (csvAfterNtfy, ntfyIsNew) = TvPreferences.mergeSeenReminderId(csvAfterLan, ntfyReminder.id)
        assertFalse(ntfyIsNew)
        assertEquals(csvAfterLan, csvAfterNtfy)

        // Bounded eviction at 200
        var csv = ""
        for (i in 1..220) {
            val (next, isNew) = TvPreferences.mergeSeenReminderId(csv, "id-$i", TvPreferences.MAX_SEEN_REMINDERS)
            assertTrue(isNew)
            csv = next
        }
        val stored = TvPreferences.parseSeenReminderIds(csv)
        assertEquals(200, stored.size)
        assertFalse(stored.contains("id-1"))
        assertFalse(stored.contains("id-20"))
        assertTrue(stored.contains("id-21"))
        assertTrue(stored.contains("id-220"))
    }

    @Test
    fun `notificationIdFor avoids TvPresenceService id 1001`() {
        val id = ReminderNotifier.notificationIdFor("550e8400-e29b-41d4-a716-446655440000")
        assertTrue(id >= 0)
        assertNotEquals(1001, id)
    }

    @Test
    fun `loopback HTTP round-trip verifies info, X-Echo-Token, Connection close, and ack body`() = runBlocking {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val reminderId = "550e8400-e29b-41d4-a716-446655440000"
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${server.localPort}"

        val acceptThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use { s ->
                            val req = readHttpRequest(s) ?: return@use
                            recorded.add(req)
                            val (code, body) = when ("${req.method} ${req.path}") {
                                "GET /api/info" -> 200 to """{"app":"Gemini Show","version":"1.0"}"""
                                "GET /api/reminders" -> 200 to """{"reminders":[{"id":"$reminderId","title":"Testtitel","details":"Testdetail","created_at":1734620000000,"source":"gemini_show"}]}"""
                                "POST /api/reminders/ack" -> 200 to """{"ok":true,"remaining":0}"""
                                else -> 404 to "{}"
                            }
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val out = s.getOutputStream()
                            out.write(
                                ("HTTP/1.1 $code OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                            )
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
            }
        }

        try {
            val client = EchoReminderClient(
                baseUrl = { baseUrl },
                token = { "echo-secret-token" },
            )

            assertTrue(client.probeInfo(baseUrl, timeoutMs = 2_000))

            val seen = mutableListOf<String>()
            val fetched = client.fetchAndAckReminders(baseUrl) { seen.add(it.id); true }
            assertEquals(listOf(reminderId), seen)
            assertEquals(1, fetched.size)

            assertEquals(3, recorded.size)
            for (req in recorded) {
                // Anybody could answer while the app is searching
                assertEquals("echo-secret-token".takeIf { req.path != "/api/info" }, req.headers["x-echo-token"])
                assertEquals("close", req.headers["connection"]?.lowercase())
            }
            val ackReq = recorded.last()
            assertEquals("POST", ackReq.method)
            assertEquals("/api/reminders/ack", ackReq.path)
            val ackJson = JSONObject(ackReq.body)
            val ids = ackJson.getJSONArray("ids")
            assertEquals(JSONArray(listOf(reminderId)).toString(), ids.toString())

            // Undelivered reminders (onReminder returns false) must NOT be acknowledged.
            recorded.clear()
            client.fetchAndAckReminders(baseUrl) { false }
            assertTrue(recorded.none { it.path == "/api/reminders/ack" })
        } finally {
            server.close()
            acceptThread.join(1_000)
        }
    }

    @Test
    fun `loopback ntfy SSE stream parses message and records lastEventId`() = runBlocking {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${server.localPort}"
        val requestedPath = AtomicReference<String>()
        val gotReminder = CompletableDeferred<String>()
        val savedEventId = AtomicReference("")

        thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    val req = readHttpRequest(s) ?: return@use
                    requestedPath.set(req.path)
                    val out = s.getOutputStream()
                    val sse = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/event-stream\r\n")
                        append("Cache-Control: no-cache\r\n\r\n")
                        append("data: {\"id\":\"open1\",\"time\":1734620000,\"event\":\"open\",\"topic\":\"demo\"}\n\n")
                        append("data: {\"id\":\"ka1\",\"time\":1734620001,\"event\":\"keepalive\",\"topic\":\"demo\"}\n\n")
                        append("data: {\"id\":\"evt77\",\"time\":1734620002,\"event\":\"message\",\"topic\":\"demo\",\"title\":\"Termin\",\"message\":\"Um 15 Uhr\",\"tags\":[\"bell\",\"rid:uuid-77\"]}\n\n")
                    }
                    out.write(sse.toByteArray(Charsets.UTF_8))
                    out.flush()
                    Thread.sleep(300)
                }
            }
        }

        val client = EchoReminderClient(baseUrl = { "" })
        val job = launch {
            client.runNtfyStream(
                ntfyBaseUrl = { baseUrl },
                topic = { "demo" },
                getLastEventId = { savedEventId.get() },
                setLastEventId = { savedEventId.set(it) },
                onReminder = { gotReminder.complete(it.id) },
            )
        }

        try {
            val rid = withTimeout(5_000) { gotReminder.await() }
            assertEquals("uuid-77", rid)
            assertEquals("evt77", savedEventId.get())
            assertEquals("/demo/sse", requestedPath.get())
        } finally {
            job.cancel()
            job.join()
            server.close()
        }
    }

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun readHttpRequest(socket: Socket): RecordedRequest? {
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = reader.readLine() ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        var contentLength = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim().lowercase()
            val value = line.substring(idx + 1).trim()
            headers[name] = value
            if (name == "content-length") contentLength = value.toIntOrNull() ?: 0
        }
        val bodyChars = CharArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = reader.read(bodyChars, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return RecordedRequest(parts[0], parts[1], headers, String(bodyChars, 0, read))
    }
}
