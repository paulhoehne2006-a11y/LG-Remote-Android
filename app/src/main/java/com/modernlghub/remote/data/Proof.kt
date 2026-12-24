package com.modernlghub.remote.data

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Finds out who answers before a code or password is said: they travel unencrypted, and in a foreign Wi-Fi anything
 * could have the address of the real device. It gets a random question that only somebody who knows the same key can
 * answer. Its address is part of the answer, so nobody can pass on the answer of the real device as theirs.
 *
 * Counterparts: `_proof` in `server.py` of Modern-LG-Hub and `Proof.kt` in GeminiShowApp. [network] has to change with
 * the network of the phone, because who answered in one says nothing about the next.
 */
class Proof(private val service: String, private val infoPath: String, private val network: () -> Any?) {

    /** Where and when. */
    private val given = AtomicReference<Pair<List<Any?>, Long>?>()

    private fun here(url: HttpUrl, key: String): List<Any?> = listOf(url.host, url.port, key, network())

    /** Whether the last one who answered at this address and in this network knew [key]. */
    fun wasGiven(url: HttpUrl, key: String): Boolean = given.get()?.first == here(url, key)

    fun forget() = given.set(null)

    /** True if whoever [chain] talks to knows [key]. Asks at most once a minute. */
    fun isGiven(chain: Interceptor.Chain, key: String): Boolean {
        val url = chain.request().url
        val here = here(url, key)
        val now = monotonicMillis()
        given.get()?.let { (where, at) -> if (where == here && now - at < VALID_MS) return true }

        val challenge = ByteArray(16).also(random::nextBytes).hex()
        val question = Request.Builder().url(url.resolve("$infoPath?challenge=$challenge")!!).header("Connection", "close").build()
        val answer = chain.proceed(question).use { parseObjectOrNull(it.peekBody(MAX_ANSWER).string())?.str("proof") }
        val right = InetAddress.getAllByName(url.host).any { answer == expected(key, it, challenge) }
        given.updateAndGet { last -> if (right) here to now else last?.takeIf { (where, _) -> where != here } }
        return right
    }

    private fun expected(key: String, address: InetAddress, challenge: String): String =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(), algorithm))
            doFinal("$service:${address.address.hex()}:$challenge".toByteArray()).hex()
        }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val VALID_MS = 60_000L
        const val MAX_ANSWER = 64 * 1024L
        val random = SecureRandom()
    }
}

/** OkHttp throws at a header that is not plain ASCII, and that would end the app. No device takes such a code anyway. */
internal fun Request.Builder.secret(name: String, value: String): Request.Builder = apply {
    if (value.isNotBlank() && value.all { it in ' '..'~' }) header(name, value)
}
