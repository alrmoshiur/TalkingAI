package com.marin.talkingai.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** A voice from Cartesia's library (or one the user cloned). */
data class CartesiaVoice(val id: String, val name: String, val gender: String, val description: String)

/**
 * Cartesia Sonic text-to-speech (API version 2026-08-14, model sonic-3.6,
 * which speaks Bangla `bn` and English), plus instant voice cloning.
 */
class Cartesia {
    var key = ""
    val ready: Boolean get() = key.isNotBlank()

    private fun open(path: String, method: String): HttpURLConnection {
        val c = URL("$BASE$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Cartesia-Version", VERSION)
        return c
    }

    /** Speaks [text] with [voiceId] into a 24 kHz WAV file. */
    suspend fun tts(text: String, voiceId: String, bangla: Boolean, mood: String, speed: Float, out: File): Boolean =
        withContext(Dispatchers.IO) {
            val conn = open("/tts/bytes", "POST")
            try {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                val gen = JSONObject().put("speed", speed.coerceIn(0.6f, 1.5f).toDouble())
                emotionFor(mood)?.let { gen.put("emotion", it) }
                val body = JSONObject()
                    .put("model_id", MODEL)
                    .put("transcript", text)
                    .put("voice", voiceId)
                    .put("language", if (bangla) "bn" else "en")
                    .put(
                        "output_format",
                        JSONObject().put("container", "wav").put("encoding", "pcm_s16le").put("sample_rate", 24000),
                    )
                    .put("generation_config", gen)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code == 200) {
                    conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
                    return@withContext true
                }
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                if (code == 402 || code == 429) throw QuotaException(explain(code, err))
                throw VoiceException(explain(code, err))
            } finally {
                conn.disconnect()
            }
        }

    /** Voices in Cartesia's library for a language ("bn" or "en"), best first. */
    suspend fun listVoices(language: String): List<CartesiaVoice> = withContext(Dispatchers.IO) {
        val conn = open("/voices?limit=100&language=${URLEncoder.encode(language, "UTF-8")}", "GET")
        try {
            val code = conn.responseCode
            val text = (if (code == 200) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code != 200) throw VoiceException(explain(code, text))
            val arr = JSONObject(text).optJSONArray("data") ?: return@withContext emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                if (id.isBlank()) null else CartesiaVoice(
                    id,
                    o.optString("name").ifBlank { id.take(8) },
                    o.optString("gender"),
                    o.optString("tagline").ifBlank { o.optString("description") }.take(60),
                )
            }.sortedWith(compareByDescending<CartesiaVoice> { it.gender == "feminine" }.thenBy { it.name })
        } finally {
            conn.disconnect()
        }
    }

    /** Instant voice clone from a WAV/MP3/OGG clip (10–60 s). Returns the new voice id. */
    suspend fun clone(clip: File, mime: String, name: String, language: String): String = withContext(Dispatchers.IO) {
        val boundary = "----marin" + UUID.randomUUID().toString().replace("-", "")
        val conn = open("/voices/clone", "POST")
        try {
            conn.doOutput = true
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            val ext = when {
                mime.contains("wav") -> "wav"
                mime.contains("ogg") -> "ogg"
                mime.contains("flac") -> "flac"
                mime.contains("webm") -> "webm"
                else -> "mp3"
            }
            DataOutputStream(conn.outputStream).use { out ->
                fun field(n: String, v: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$n\"\r\n\r\n")
                    out.write(v.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }
                field("name", name)
                field("language", language)
                field("description", "Made in Marin AI from the owner's own recording")
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"clip\"; filename=\"voice.$ext\"\r\n")
                out.writeBytes("Content-Type: $mime\r\n\r\n")
                clip.inputStream().use { it.copyTo(out) }
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val code = conn.responseCode
            val text = (if (code == 200) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code != 200) throw VoiceException(explain(code, text))
            JSONObject(text).optString("id").ifBlank { throw VoiceException("Cartesia gave no voice id: ${text.take(200)}") }
        } finally {
            conn.disconnect()
        }
    }

    /** Removes a cloned voice from the user's Cartesia account (best effort). */
    suspend fun deleteVoice(id: String) = withContext(Dispatchers.IO) {
        try {
            val conn = open("/voices/${URLEncoder.encode(id, "UTF-8")}", "DELETE")
            try { conn.responseCode } finally { conn.disconnect() }
        } catch (_: Exception) {}
    }

    private fun explain(code: Int, body: String): String {
        val msg = try {
            val o = JSONObject(body)
            o.optString("message").ifBlank { o.optString("error") }.ifBlank { body }
        } catch (_: Exception) {
            body
        }.take(250)
        return when (code) {
            401, 403 -> "Cartesia key ভুল · Cartesia key rejected ($msg)"
            402 -> "Cartesia credit শেষ · Out of Cartesia credits ($msg)"
            429 -> "Cartesia-তে অনেক বেশি request/কোটা শেষ · Cartesia rate limit ($msg)"
            else -> "Cartesia error $code: $msg"
        }
    }

    companion object {
        private const val BASE = "https://api.cartesia.ai"
        const val VERSION = "2026-08-14"
        const val MODEL = "sonic-3.6"

        /** Her mood → Cartesia emotion (null = let the model read the text's feeling). */
        fun emotionFor(mood: String): String? = when (mood) {
            "happy", "laughing" -> "happy"
            "excited" -> "excited"
            "love", "shy" -> "affectionate"
            "calm" -> "calm"
            "curious" -> "curious"
            "thinking" -> "contemplative"
            "surprised" -> "surprised"
            "sad" -> "sad"
            "angry" -> "frustrated"
            else -> null
        }
    }
}
