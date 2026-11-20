package com.marin.talkingai.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * The user's own voice server (a Gemini TTS app):
 *   POST {base}/tts           {text, voiceId, style, speed, format:"wav"} → WAV audio
 *   POST {base}/voices/clone  multipart file, name, description → a reusable voiceId
 */
class VoiceServer {
    /** e.g. https://my-app-123.asia-east1.run.app/api/v1 */
    var baseUrl = ""

    val ready: Boolean get() = baseUrl.isNotBlank()

    private fun base(): String {
        var u = baseUrl.trim().trimEnd('/')
        if (u.endsWith("/tts")) u = u.removeSuffix("/tts")
        if (!u.contains("/api/")) u = "$u/api/v1"
        return u
    }

    /** Speaks [text] with [voiceId] and saves a WAV file. */
    suspend fun tts(text: String, voiceId: String, style: String, speed: Float, out: File): Boolean = withContext(Dispatchers.IO) {
        val conn = URL("${base()}/tts").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "audio/wav, application/json")
            val body = JSONObject()
                .put("text", text)
                .put("voiceId", voiceId)
                .put("style", style)
                .put("speed", speed.toDouble())
                .put("format", "wav")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            checkPrivate(conn, code)
            if (code == 429) throw QuotaException(explain(code, conn.errorStream?.bufferedReader()?.readText().orEmpty()))
            if (code !in 200..299) throw VoiceException(explain(code, conn.errorStream?.bufferedReader()?.readText().orEmpty()))
            val bytes = conn.inputStream.use { it.readBytes() }
            val type = conn.contentType.orEmpty()
            when {
                bytes.size > 12 && String(bytes, 0, 4) == "RIFF" -> out.writeBytes(bytes)
                type.contains("json") -> {
                    // Some servers wrap the audio as base64 inside JSON.
                    val b64 = findString(JSONObject(String(bytes)), setOf("audio", "audioContent", "data", "wav", "base64"))
                        ?: throw VoiceException("Voice server: no audio in the reply")
                    val raw = android.util.Base64.decode(b64.substringAfter("base64,"), android.util.Base64.DEFAULT)
                    if (raw.size > 12 && String(raw, 0, 4) == "RIFF") out.writeBytes(raw)
                    else ElevenLabs.writeWav(out, raw, 24000) // raw 16-bit PCM (Gemini: 24 kHz mono)
                }
                else -> ElevenLabs.writeWav(out, bytes, 24000)
            }
            true
        } finally {
            conn.disconnect()
        }
    }

    /** Uploads a voice sample and returns the new voiceId. */
    suspend fun clone(file: File, mime: String, name: String, description: String): String = withContext(Dispatchers.IO) {
        val boundary = "----marin" + UUID.randomUUID().toString().replace("-", "")
        val conn = URL("${base()}/voices/clone").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            val ext = when {
                mime.contains("wav") -> "wav"
                mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
                mime.contains("ogg") -> "ogg"
                else -> "m4a"
            }
            DataOutputStream(conn.outputStream).use { out ->
                fun field(n: String, v: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$n\"\r\n\r\n")
                    out.write(v.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }
                field("name", name)
                field("description", description)
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"voice.$ext\"\r\n")
                out.writeBytes("Content-Type: $mime\r\n\r\n")
                file.inputStream().use { it.copyTo(out) }
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val code = conn.responseCode
            checkPrivate(conn, code)
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw VoiceException(explain(code, text))
            val json = try { JSONObject(text) } catch (e: Exception) { throw VoiceException("Voice server reply wasn't JSON: ${text.take(200)}") }
            findString(json, setOf("voiceId", "voice_id", "id")) ?: throw VoiceException("Voice server gave no voiceId: ${text.take(200)}")
        } finally {
            conn.disconnect()
        }
    }

    /** A quick check that the server answers with audio. Returns null when OK, else the problem. */
    suspend fun test(voiceId: String, cacheDir: File): String? = try {
        val f = File(cacheDir, "server_test.wav")
        tts("হাই!", voiceId, "natural", 1f, f)
        f.delete()
        null
    } catch (e: VoiceException) {
        e.message
    } catch (e: Exception) {
        "Can't reach the voice server: ${e.message}"
    }

    private fun checkPrivate(conn: HttpURLConnection, code: Int) {
        val loc = conn.getHeaderField("Location").orEmpty()
        val type = conn.contentType.orEmpty()
        if (code in 300..399 || loc.contains("cookie_check") || (code in 200..299 && type.contains("text/html"))) {
            throw VoiceException(
                "এই লিংকটা AI Studio-র প্রাইভেট প্রিভিউ (শুধু আপনার ব্রাউজারে লগইন থাকলে চলে)। AI Studio-তে অ্যাপটা Deploy (Cloud Run) করে যে public লিংক পাবেন সেটা দিন। · " +
                    "This is a private AI Studio preview link. Deploy the app to Cloud Run and paste the public URL.",
            )
        }
    }

    private fun explain(code: Int, body: String): String {
        val msg = try {
            val o = JSONObject(body)
            o.optString("error").ifBlank { o.optString("message") }.ifBlank { body }
        } catch (_: Exception) {
            body
        }.take(250)
        return "Voice server error $code: $msg"
    }

    private fun findString(o: Any?, keys: Set<String>): String? {
        when (o) {
            is JSONObject -> {
                for (k in keys) if (o.has(k) && o.opt(k) is String && o.getString(k).isNotBlank()) return o.getString(k)
                for (k in o.keys()) findString(o.opt(k), keys)?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) findString(o.opt(i), keys)?.let { return it }
        }
        return null
    }

    companion object {
        /** Gemini's built-in voices with their character. */
        val VOICES = listOf(
            "Leda" to "Leda — youthful (F)", "Zephyr" to "Zephyr — bright (F)", "Aoede" to "Aoede — breezy (F)",
            "Kore" to "Kore — firm (F)", "Achernar" to "Achernar — soft (F)", "Vindemiatrix" to "Vindemiatrix — gentle (F)",
            "Sulafat" to "Sulafat — warm (F)", "Despina" to "Despina — smooth (F)", "Laomedeia" to "Laomedeia — upbeat (F)",
            "Autonoe" to "Autonoe — bright (F)", "Callirrhoe" to "Callirrhoe — easy-going (F)", "Erinome" to "Erinome — clear (F)",
            "Pulcherrima" to "Pulcherrima — forward (F)", "Gacrux" to "Gacrux — mature (F)",
            "Charon" to "Charon — informative (M)", "Puck" to "Puck — upbeat (M)", "Fenrir" to "Fenrir — excitable (M)",
            "Orus" to "Orus — firm (M)", "Iapetus" to "Iapetus — clear (M)", "Umbriel" to "Umbriel — easy-going (M)",
            "Algieba" to "Algieba — smooth (M)", "Achird" to "Achird — friendly (M)", "Sadachbia" to "Sadachbia — lively (M)",
            "Enceladus" to "Enceladus — breathy (M)", "Schedar" to "Schedar — even (M)", "Alnilam" to "Alnilam — firm (M)",
        )
    }
}
