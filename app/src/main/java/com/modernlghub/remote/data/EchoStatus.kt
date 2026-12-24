package com.modernlghub.remote.data

import okio.BufferedSource
import org.json.JSONObject

/** Answer of the Echo Show to a request for its status or camera. */
sealed interface EchoReply {
    data class Ok(val status: EchoStatus) : EchoReply

    /** The code is missing, wrong, or was renewed on the Echo Show. */
    data object NeedsCode : EchoReply

    /** The app on the Echo Show is older than this feature. */
    data object TooOld : EchoReply
    data object Offline : EchoReply

    /** The Echo Show says no and gives a reason the user can read. */
    data class Refused(val reason: String) : EchoReply

    companion object {
        fun refused(code: Int, body: String): EchoReply = when (code) {
            401 -> NeedsCode
            404 -> TooOld
            else -> Refused(parseObjectOrNull(body)?.str("error").orEmpty().ifBlank { "Der Echo Show antwortet mit Fehler $code" })
        }
    }
}

/** [id] is null when the app on the Echo Show is too old to delete it from here. */
data class EchoTimer(val label: String, val endAt: Long, val isAlarm: Boolean, val id: Int? = null)

/** What the phone can do to the timers and alarms of the Echo Show. */
sealed interface TimerChange {
    /** Rings the next time the clock of the Echo Show reads this time. */
    data class Alarm(val hour: Int, val minute: Int, val label: String = "") : TimerChange
    data class Countdown(val minutes: Int, val label: String = "") : TimerChange
    data class Delete(val id: Int) : TimerChange
}

/** `GET /api/status` of the Echo Show. Every field is optional, so either app can be updated first. */
data class EchoStatus(
    val version: String = "",
    val uptimeSec: Long? = null,
    val voice: String = "",
    val voiceOk: Boolean = true,
    val wifiDbm: Int? = null,
    val cpuPercent: Int? = null,
    val tempC: Int? = null,
    val memoryFreeMb: Int? = null,
    val memoryTotalMb: Int? = null,
    val storageFreeMb: Int? = null,
    val storageTotalMb: Int? = null,
    val lampsOn: Int = 0,
    val lampsTotal: Int = 0,
    val music: String = "",
    val timers: List<EchoTimer> = emptyList(),
    val timersSettable: Boolean = false,
    val seesTv: Boolean = false,
    val lastCrash: String = "",
    val cameraExists: Boolean = false,
    val cameraAllowed: Boolean = false,
) {
    companion object {
        fun parse(body: String): EchoStatus? {
            val root = parseObjectOrNull(body) ?: return null
            val camera = root.optJSONObject("camera") ?: return null // something else answers on this port
            val voice = root.obj("voice")
            val lamps = root.obj("lamps")
            val music = root.obj("music")
            val timers = root.optJSONArray("timers")
            return EchoStatus(
                version = root.str("version"),
                uptimeSec = root.doubleOrNull("uptime_s")?.toLong(),
                voice = voice.str("text"),
                voiceOk = voice.bool("ok", true),
                wifiDbm = root.intOrNull("wifi_dbm"),
                cpuPercent = root.intOrNull("cpu_percent"),
                tempC = root.intOrNull("temp_c"),
                memoryFreeMb = root.obj("memory").intOrNull("free_mb"),
                memoryTotalMb = root.obj("memory").intOrNull("total_mb"),
                storageFreeMb = root.obj("storage").intOrNull("free_mb"),
                storageTotalMb = root.obj("storage").intOrNull("total_mb"),
                lampsOn = lamps.intOrNull("on") ?: 0,
                lampsTotal = lamps.intOrNull("total") ?: 0,
                music = listOf(music.str("title"), music.str("artist")).filter { it.isNotBlank() }.joinToString(" · "),
                timers = (0 until (timers?.length() ?: 0)).mapNotNull { i -> timers?.optJSONObject(i)?.let(::timer) }.sortedBy { it.endAt },
                timersSettable = root.bool("timers_settable"),
                seesTv = root.obj("tv").bool("online"),
                lastCrash = root.str("last_crash"),
                cameraExists = camera.bool("exists"),
                cameraAllowed = camera.bool("allowed"),
            )
        }

        private fun timer(o: JSONObject) = EchoTimer(o.str("label"), o.doubleOrNull("end_at")?.toLong() ?: 0L, o.bool("alarm"), o.intOrNull("id"))
    }
}

/** Reads the pictures out of a `multipart/x-mixed-replace` stream. */
object Mjpeg {
    private const val MAX_PICTURE = 4L * 1024 * 1024

    /** The next JPEG, or null at the end of the stream or when it makes no sense. */
    fun next(source: BufferedSource): ByteArray? {
        var length = -1L
        while (true) {
            val line = source.readUtf8Line() ?: return null
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toLongOrNull() ?: return null
            // The blank line after the headers; the one between two pictures comes before any length
            if (line.isEmpty() && length >= 0) break
        }
        if (length !in 1..MAX_PICTURE) return null
        return source.readByteArray(length)
    }
}
