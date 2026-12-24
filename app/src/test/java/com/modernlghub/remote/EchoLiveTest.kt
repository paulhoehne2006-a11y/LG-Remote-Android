package com.modernlghub.remote

import com.modernlghub.remote.data.EchoReminderClient
import com.modernlghub.remote.data.EchoReply
import com.modernlghub.remote.data.EchoStatus
import com.modernlghub.remote.data.EchoTimer
import com.modernlghub.remote.data.Mjpeg
import com.modernlghub.remote.data.TimerChange
import com.modernlghub.remote.ui.screens.duration
import com.modernlghub.remote.ui.screens.nextAt
import com.modernlghub.remote.ui.screens.ringsIn
import com.modernlghub.remote.ui.screens.usage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Status and live camera of the Echo Show, as `ReminderHub` in GeminiShowApp serves them. */
class EchoLiveTest {

    private val statusJson = """
        {"version":"4.0","uptime_s":93784,"voice":{"text":"Sprache bereit","ok":true},"wifi_dbm":-58,"cpu_percent":34,"temp_c":52,
         "memory":{"free_mb":312,"total_mb":960},"storage":{"free_mb":2100,"total_mb":5200},
         "lamps":{"on":2,"total":7},"music":{"title":"Song","artist":"Band"},
         "timers":[{"label":"Pizza","end_at":2000,"alarm":false},{"label":"Wecker","end_at":1000,"alarm":true}],
         "tv":{"online":true},"last_crash":null,"camera":{"exists":true,"allowed":true,"viewers":0}}
    """.trimIndent()

    /** One canned answer per connection; [answer] gets the request headers. */
    private fun server(answer: (Socket, List<String>) -> Unit): Pair<ServerSocket, String> {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        s.use {
                            val reader = it.getInputStream().bufferedReader()
                            answer(it, generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList())
                        }
                    }
                }
            }
        }
        return server to "http://127.0.0.1:${server.localPort}"
    }

    private fun Socket.reply(status: String, body: String) = getOutputStream().run {
        write("HTTP/1.1 $status\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
        flush()
    }

    @Test fun `status is parsed and nulls stay harmless`() {
        val s = EchoStatus.parse(statusJson)!!
        assertEquals("Sprache bereit", s.voice)
        assertEquals("Song · Band", s.music)
        assertEquals(listOf("Wecker", "Pizza"), s.timers.map { it.label })
        assertEquals("", s.lastCrash)
        assertEquals(34 to 52, s.cpuPercent to s.tempC)
        assertTrue(s.cameraAllowed)
        val bare = EchoStatus.parse("""{"camera":{},"music":null,"wifi_dbm":null}""")!!
        assertEquals("", bare.music)
        assertNull(bare.wifiDbm)
        assertNull(bare.cpuPercent)
        assertNull(EchoStatus.parse("<html>"))
        assertNull(EchoStatus.parse("{}"))
    }

    @Test fun `code is sent and each refusal is told apart`() = runBlocking {
        val (server, url) = server { s, request ->
            when {
                "X-Echo-Code: ABCD2345" in request -> s.reply("200 OK", statusJson)
                "X-Echo-Code: ALT" in request -> s.reply("404 Not Found", "{}")
                "X-Echo-Code: AUS" in request -> s.reply("403 Forbidden", """{"error":"Die Kamera ist aus"}""")
                else -> s.reply("401 Unauthorized", "{}")
            }
        }
        var code = ""
        val client = EchoReminderClient(baseUrl = { url }, pairCode = { code })
        assertEquals(EchoReply.NeedsCode, client.fetchStatus())
        code = "ABCD2345"
        assertEquals("4.0", (client.fetchStatus() as EchoReply.Ok).status.version)
        code = "ALT"
        assertEquals(EchoReply.TooOld, client.fetchStatus())
        code = "AUS"
        assertEquals(EchoReply.Refused("Die Kamera ist aus"), client.streamCamera { _, _ -> })
        server.close()
    }

    @Test fun `timers are set and deleted, each answer is the new status`() = runBlocking {
        val seen = CopyOnWriteArrayList<String>()
        // The helper reads only headers, so this server also has to take the body
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) runCatching { server.accept() }.getOrNull()?.use { s ->
                val input = s.getInputStream().buffered()
                val head = Buffer()
                while (!head.snapshot().utf8().endsWith("\r\n\r\n")) head.writeByte(input.read())
                val text = head.readUtf8()
                val length = Regex("Content-Length: (\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: 0
                seen += text.lineSequence().first().removeSuffix(" HTTP/1.1") + " " + String(input.readNBytes(length))
                s.reply("200 OK", """{"camera":{},"timers_settable":true,"timers":[{"id":4,"label":"Tee","end_at":9,"alarm":false}]}""")
            } ?: break
        }
        val client = EchoReminderClient(baseUrl = { "http://127.0.0.1:${server.localPort}" }, pairCode = { "ABCD2345" })
        val status = (client.changeTimers(TimerChange.Countdown(5, "Tee")) as EchoReply.Ok).status
        assertTrue(status.timersSettable)
        assertEquals(EchoTimer("Tee", 9, false, 4), status.timers.single())
        client.changeTimers(TimerChange.Alarm(7, 30))
        client.changeTimers(TimerChange.Delete(4))
        server.close()
        assertEquals(listOf("POST /api/timers", "POST /api/timers", "DELETE /api/timers?id=4"), seen.map { it.substringBefore(" {").trim() })
        val timer = org.json.JSONObject(seen[0].substringAfter("timers "))
        assertEquals(300, timer.getInt("seconds"))
        assertEquals("Tee", timer.getString("label"))
        val alarm = org.json.JSONObject(seen[1].substringAfter("timers "))
        assertEquals(7 to 30, alarm.getInt("hour") to alarm.getInt("minute"))
    }

    @Test fun `next ring and remaining time`() {
        val now = nextAt(12, 0, 0)
        assertEquals(now + 60_000, nextAt(12, 1, now))
        assertTrue(nextAt(12, 0, now) - now in 23 * 3_600_000L..25 * 3_600_000L) // same minute means tomorrow
        assertEquals("in 1 Min.", ringsIn(now + 1, now))
        assertEquals("in 8 Std. 39 Min.", ringsIn(now + 519 * 60_000L, now))
        assertEquals("jetzt", ringsIn(now - 5_000, now))
    }

    @Test fun `camera delivers pictures and hangs up at once when cancelled`() = runBlocking {
        val hungUp = CompletableDeferred<Unit>()
        val (server, url) = server { s, _ ->
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=bild\r\nX-Rotation: 90\r\nConnection: close\r\n\r\n".toByteArray())
            try {
                while (true) {
                    out.write("--bild\r\nContent-Type: image/jpeg\r\nContent-Length: 3\r\n\r\nabc\r\n".toByteArray())
                    out.flush()
                    Thread.sleep(20)
                }
            } finally {
                hungUp.complete(Unit)
            }
        }
        val got = CopyOnWriteArrayList<Pair<String, Int>>()
        val three = CompletableDeferred<Unit>()
        val job = launch {
            EchoReminderClient(baseUrl = { url }).streamCamera { jpeg, rotation ->
                got += String(jpeg) to rotation
                if (got.size == 3) three.complete(Unit)
            }
        }
        withTimeout(5_000) { three.await() }
        withTimeout(1_000) { job.cancelAndJoin() }
        withTimeout(3_000) { hungUp.await() }
        assertEquals("abc" to 90, got.first())
        server.close()
    }

    @Test fun `unreachable echo is not a crash`() = runBlocking {
        assertEquals(EchoReply.Offline, EchoReminderClient(baseUrl = { "" }).fetchStatus())
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(EchoReply.Offline, EchoReminderClient(baseUrl = { "http://127.0.0.1:$port" }).fetchStatus())
    }

    @Test fun `picture reader survives odd streams`() {
        val two = Buffer().writeUtf8("--b\r\nContent-Length: 2\r\n\r\n\r\n\r\n--b\r\ncontent-length: 1\r\n\r\nx\r\n")
        assertArrayEquals("\r\n".toByteArray(), Mjpeg.next(two))
        assertArrayEquals("x".toByteArray(), Mjpeg.next(two))
        assertNull(Mjpeg.next(two))
        assertNull(Mjpeg.next(Buffer().writeUtf8("--b\r\nContent-Length: 99999999999\r\n\r\n")))
    }

    @Test fun `numbers read naturally`() {
        assertEquals("312 MB von 960 MB frei", usage(312, 960))
        assertEquals("2,1 GB von 5,1 GB frei", usage(2100, 5200))
        assertNull(usage(null, 960))
        assertEquals("1 Tag, 2 Std.", duration(93_784))
        assertEquals("5 Min.", duration(300))
    }
}
