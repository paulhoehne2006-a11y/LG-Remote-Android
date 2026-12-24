package com.modernlghub.remote.data

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

class Answer(val code: Int, val body: String, val header: String? = null)

/** Answers like Modern-LG-Hub or the Echo Show, as far as codes and passwords matter. */
class FakeDevice(private val service: String, private val infoPath: String) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    /** Blank: this version cannot prove itself yet. */
    @Volatile var key = ""
    @Volatile var address = "7f000001"
    @Volatile var answer: (path: String, secrets: List<String>) -> Answer = { _, _ -> Answer(200, "{}") }

    /** Path and secrets of every request. */
    val heard = CopyOnWriteArrayList<Pair<String, List<String>>>()
    val heardSecrets get() = heard.flatMap { it.second }

    init {
        thread(isDaemon = true) { runCatching { while (true) server.accept().use(::serve) } }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().bufferedReader()
        val lines = generateSequence(input::readLine).takeWhile { it.isNotEmpty() }.toList()
        val headers = lines.drop(1).associate { it.substringBefore(": ").lowercase() to it.substringAfter(": ") }
        repeat(headers["content-length"]?.toInt() ?: 0) { input.read() }
        val target = lines.first().split(' ')[1]
        val path = target.substringBefore('?')
        val secrets = listOf("x-hub-token", "x-echo-code", "x-echo-token").mapNotNull { headers[it] }
        heard += path to secrets
        val reply = if (path != infoPath) answer(path, secrets) else {
            val proof = if (key.isEmpty()) "" else ""","proof":"${proof(target.substringAfter("challenge=", ""))}""""
            Answer(200, """{"service":"Modern LG Hub Backend, Gemini Show"$proof}""")
        }
        val body = reply.body.toByteArray()
        val extra = reply.header?.let { "$it\r\n" }.orEmpty()
        s.getOutputStream().write("HTTP/1.0 ${reply.code} X\r\nContent-Length: ${body.size}\r\n$extra\r\n".toByteArray() + body)
    }

    private fun proof(challenge: String) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
        doFinal("$service:$address:$challenge".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    override fun close() = server.close()
}

/** The TV with a password. */
fun fakeHub(password: String, address: String = "7f000001") = FakeDevice("lg-hub", "/api").apply {
    key = password
    this.address = address
    answer = { _, secrets ->
        if (secrets == listOf(password)) Answer(200, """{"tv":{"power":"Active"}}""")
        else Answer(401, """{"error":"Missing or wrong X-Hub-Token"}""")
    }
}

/** An Echo Show that knows the password of the TV. */
fun fakeEcho(code: String, tvPassword: String) = FakeDevice("echo-show", "/api/info").apply {
    key = "5e".repeat(32)
    answer = { path, secrets ->
        when {
            code !in secrets -> Answer(401, """{"error":"Missing or wrong X-Echo-Code"}""")
            path == "/api/tv" -> Answer(200, """{"password":"$tvPassword"}""", "X-Echo-Key: $key")
            path == "/api/reminders" -> Answer(200, """{"reminders":[{"id":"1","title":"Tee"}]}""", "X-Echo-Key: $key")
            else -> Answer(200, """{"camera":{}}""", "X-Echo-Key: $key")
        }
    }
}
