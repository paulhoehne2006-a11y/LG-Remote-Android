package com.modernlghub.remote.data

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** In a foreign Wi-Fi anything could have the address of the TV or the Echo Show. */
class ForeignWifiTest {

    private val devices = mutableListOf<FakeDevice>()

    @After fun stop() = devices.forEach { it.close() }

    // ---------------------------------------------------------------- TV

    private fun hub(password: String, address: String = "7f000001") = fakeHub(password, address).also { devices += it }

    @Test fun `the hub that knows the token gets it and is asked only once`() = runBlocking {
        val hub = hub(TOKEN)
        val api = HubApi(baseUrl = { hub.url }, token = { TOKEN })
        repeat(3) { assertTrue(api.get(HubPaths.STATUS).isOk) }
        assertTrue(api.post(HubPaths.QUICK).isOk)
        assertEquals(listOf("/api" to emptyList<String>()), hub.heard.filter { it.second.isEmpty() })
        assertEquals(5, hub.heard.size)
    }

    @Test fun `nobody else gets the token`() = runBlocking {
        val thief = hub("somebody else's token")
        val relay = hub(TOKEN, address = "c0a8b21e") // passes on the answer of the real TV, which has another address
        val old = hub("") // cannot prove anything
        for (hub in listOf(thief, relay, old)) {
            val api = HubApi(baseUrl = { hub.url }, token = { TOKEN })
            assertFalse(api.get(HubPaths.STATUS).isOk)
            assertFalse(api.post(HubPaths.QUICK).isOk)
            api.client.newCall(Request.Builder().url(api.iconUrl("netflix")).build()).execute().close()
            assertTrue(hub.heard.size >= 3)
            assertEquals(emptyList<String>(), hub.heardSecrets)
        }
    }

    @Test fun `the search for the hub never says the token`() = runBlocking {
        val hub = hub(TOKEN)
        val api = HubApi(baseUrl = { hub.url }, token = { TOKEN })
        assertTrue(TvRepository.isHubAnswer(api.get(HubPaths.INFO, base = hub.url)))
        assertEquals(emptyList<String>(), hub.heardSecrets)
    }

    @Test fun `a TV that has lost its token can still be used`() = runBlocking {
        val hub = hub("").apply { answer = { _, _ -> Answer(200, "{}") } }
        val api = HubApi(baseUrl = { hub.url }, token = { TOKEN })
        assertTrue(api.get(HubPaths.STATUS).isOk)
        assertFalse(api.hubIsFamiliar)
        assertEquals(emptyList<String>(), hub.heardSecrets)
    }

    @Test fun `without a token nothing is asked`() = runBlocking {
        val hub = hub("")
        HubApi(baseUrl = { hub.url }).get(HubPaths.STATUS)
        assertEquals(listOf(HubPaths.STATUS to emptyList<String>()), hub.heard.toList())
    }

    @Test fun `after a change of network the hub has to prove itself again`() = runBlocking {
        val hub = hub(TOKEN)
        var network = "home"
        val api = HubApi(baseUrl = { hub.url }, token = { TOKEN }, network = { network })
        assertTrue(api.get(HubPaths.STATUS).isOk)
        assertTrue(api.hubIsFamiliar)
        network = "hotel"
        hub.key = "" // something else has the address of the TV here
        hub.heard.clear()
        assertFalse(api.get(HubPaths.STATUS).isOk)
        assertFalse(api.hubIsFamiliar)
        assertEquals(emptyList<String>(), hub.heardSecrets)
    }

    @Test fun `another way through the VPN needs a new proof`() = runBlocking {
        val hub = hub(TOKEN)
        var wifiBlocked = false
        val wifi = object : SocketFactory() {
            override fun createSocket(): Socket = if (wifiBlocked) throw ConnectException("blocked by the VPN") else Socket()
            override fun createSocket(host: String, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: InetAddress, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) = throw UnsupportedOperationException()
        }
        val api = HubApi(baseUrl = { hub.url }, token = { TOKEN }, socketFactoryFor = { wifi })
        assertTrue(api.get(HubPaths.STATUS).isOk)
        wifiBlocked = true
        hub.key = ""
        hub.heard.clear()
        assertFalse(api.get(HubPaths.STATUS).isOk)
        assertEquals(listOf("/api", HubPaths.STATUS), hub.heard.map { it.first })
        assertEquals(emptyList<String>(), hub.heardSecrets)
    }

    @Test fun `a token learned after a refusal is used at once`() = runBlocking {
        val hub = hub(TOKEN)
        var token = ""
        var asked = 0
        val api = HubApi(baseUrl = { hub.url }, token = { token }, findToken = { asked++; token = TOKEN; true })
        assertTrue(api.post(HubPaths.QUICK).isOk)
        assertTrue(api.post(HubPaths.QUICK).isOk)
        assertEquals(1, asked)
        assertEquals(listOf(HubPaths.QUICK, "/api", HubPaths.QUICK, HubPaths.QUICK), hub.heard.map { it.first })
    }

    @Test fun `without a new token a refusal stays a refusal`() = runBlocking {
        val hub = hub(TOKEN)
        val api = HubApi(baseUrl = { hub.url }, findToken = { false })
        assertEquals(401, (api.get(HubPaths.STATUS) as HubResult.Rejected).code)
        assertEquals(1, hub.heard.size)
    }

    @Test fun `a token that fits into no header does not end the app`() = runBlocking {
        val hub = hub("geheimes Paßwort")
        val api = HubApi(baseUrl = { hub.url }, token = { "geheimes Paßwort" })
        assertEquals(401, (api.get(HubPaths.STATUS) as HubResult.Rejected).code)
    }

    // ---------------------------------------------------------------- Echo Show

    private fun echo() = fakeEcho(CODE, TOKEN).also { devices += it }

    /** What the phone keeps about the Echo Show. */
    private class Phone(url: String, var code: String = CODE, var key: String = "", var network: String = "home") {
        val client = EchoReminderClient(
            baseUrl = { url }, token = { "" }, pairCode = { code }, key = { key }, onKey = { key = it }, network = { network },
        )
    }

    @Test fun `the search for the Echo Show never says the code`() = runBlocking {
        val echo = echo()
        assertTrue(EchoReminderClient(baseUrl = { "" }, token = { TOKEN }, pairCode = { CODE }).probeInfo(echo.url))
        assertEquals(emptyList<String>(), echo.heardSecrets)
    }

    @Test fun `the Echo Show that took the code is recognised from then on`() = runBlocking {
        val echo = echo()
        val phone = Phone(echo.url)
        assertTrue(phone.client.fetchStatus() is EchoReply.Ok)
        assertEquals(KEY, phone.key)
        assertEquals(listOf("/api/status" to listOf(CODE)), echo.heard.toList())
        assertTrue(phone.client.fetchStatus() is EchoReply.Ok)
        assertEquals("Tee", phone.client.fetchReminders()?.single()?.title)
        assertEquals(listOf("/api/status", "/api/info", "/api/status", "/api/reminders"), echo.heard.map { it.first })
    }

    @Test fun `nobody else gets the code or is believed`() = runBlocking {
        val thief = echo().apply {
            key = "0".repeat(64)
            answer = { path, _ -> Answer(200, if (path == "/api/tv") """{"password":"evil"}""" else """{"camera":{},"reminders":[{"id":"1","title":"evil"}]}""", "X-Echo-Key: $key") }
        }
        val phone = Phone(thief.url, key = KEY)
        assertEquals(EchoReply.NeedsCode, phone.client.fetchStatus())
        assertEquals(EchoReply.NeedsCode, phone.client.changeTimers(TimerChange.Countdown(5)))
        assertEquals(null, phone.client.fetchReminders())
        assertEquals(null, phone.client.fetchTvPassword())
        assertEquals(KEY, phone.key)
        assertEquals("only the question", setOf("/api/info" to emptyList<String>()), thief.heard.toSet())
    }

    @Test fun `in another network the Echo Show has to prove itself again`() = runBlocking {
        val echo = echo()
        val phone = Phone(echo.url, key = KEY)
        assertTrue(phone.client.fetchStatus() is EchoReply.Ok)
        phone.network = "hotel"
        echo.key = ""
        echo.heard.clear()
        assertEquals(EchoReply.NeedsCode, phone.client.fetchStatus())
        assertEquals(emptyList<String>(), echo.heardSecrets)
    }

    @Test fun `an Echo Show without the proof still works with the code`() = runBlocking {
        val old = echo().apply { key = ""; answer = { _, secrets -> if (CODE in secrets) Answer(200, """{"camera":{}}""") else Answer(401, "{}") } }
        val phone = Phone(old.url)
        repeat(2) { assertTrue(phone.client.fetchStatus() is EchoReply.Ok) }
        assertEquals("", phone.key)
        assertEquals(null, phone.client.fetchTvPassword())
    }

    @Test fun `only something that looks like a key is kept`() = runBlocking {
        val echo = echo().apply { key = "x" }
        val phone = Phone(echo.url)
        assertTrue(phone.client.fetchStatus() is EchoReply.Ok)
        assertEquals("", phone.key)
    }

    @Test fun `the Echo Show tells the password of the TV to a phone with the code`() = runBlocking {
        val echo = echo()
        assertEquals(TOKEN, Phone(echo.url).client.fetchTvPassword())
        echo.heard.clear()
        assertEquals(null, Phone(echo.url, code = "").client.fetchTvPassword())
        assertEquals("nothing to show, nothing to ask", 0, echo.heard.size)
        echo.answer = { _, _ -> Answer(200, """{"password":""}""") }
        assertEquals("the TV has none", null, Phone(echo.url).client.fetchTvPassword())
        echo.answer = { _, _ -> Answer(404, "{}") }
        assertEquals("too old", null, Phone(echo.url).client.fetchTvPassword())
    }

    @Test fun `a code that fits into no header does not end the app`() = runBlocking {
        assertEquals(EchoReply.NeedsCode, Phone(echo().url, code = "ÄBCD2345").client.fetchStatus())
    }

    private companion object {
        const val TOKEN = "a long token that nobody guesses"
        const val CODE = "ABCD2345"
        val KEY = "5e".repeat(32)
    }
}
