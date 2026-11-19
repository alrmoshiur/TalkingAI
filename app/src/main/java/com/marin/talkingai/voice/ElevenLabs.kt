package com.marin.talkingai.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * ElevenLabs: makes a voice from the user's own recordings (instant voice
 * cloning) and speaks with it. Only for voices the user owns or has permission
 * to use — the app asks for a spoken consent recording before creating one.
 */
class ElevenLabs {
    var key = ""

    val ready: Boolean get() = key.isNotBlank()

    /** Uploads the samples and returns the new voice id. */
    suspend fun createVoice(name: String, samples: List<Pair<File, String>>, description: String): String =
        withContext(Dispatchers.IO) {
            val boundary = "----marin" + UUID.randomUUID().toString().replace("-", "")
            val conn = URL("$BASE/v1/voices/add").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 20_000
                conn.readTimeout = 120_000
                conn.doOutput = true
                conn.setRequestProperty("xi-api-key", key)
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                DataOutputStream(conn.outputStream).use { out ->
                    fun field(n: String, v: String) {
                        out.writeBytes("--$boundary\r\n")
                        out.writeBytes("Content-Disposition: form-data; name=\"$n\"\r\n\r\n")
                        out.write(v.toByteArray(Charsets.UTF_8))
                        out.writeBytes("\r\n")
                    }
                    field("name", name)
                    field("description", description)
                    field("remove_background_noise", "true")
                    samples.forEachIndexed { i, (file, mime) ->
                        out.writeBytes("--$boundary\r\n")
                        out.writeBytes("Content-Disposition: form-data; name=\"files\"; filename=\"sample$i.${ext(mime)}\"\r\n")
                        out.writeBytes("Content-Type: $mime\r\n\r\n")
                        file.inputStream().use { it.copyTo(out) }
                        out.writeBytes("\r\n")
                    }
                    out.writeBytes("--$boundary--\r\n")
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
                if (code !in 200..299) throw VoiceException(explain(code, body))
                JSONObject(body).optString("voice_id").ifBlank { throw VoiceException("ElevenLabs gave no voice id: $body") }
            } finally {
                conn.disconnect()
            }
        }

    suspend fun deleteVoice(voiceId: String) = withContext(Dispatchers.IO) {
        val conn = URL("$BASE/v1/voices/$voiceId").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "DELETE"
            conn.setRequestProperty("xi-api-key", key)
            conn.responseCode
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }
    }

    /** Speaks [text] with the voice and writes a 24 kHz WAV file. */
    suspend fun synth(voiceId: String, text: String, bangla: Boolean, mood: String, out: File): Boolean =
        withContext(Dispatchers.IO) {
            // eleven_v3 speaks Bangla; the flash model is quicker for English.
            val models = if (bangla) listOf("eleven_v3", "eleven_multilingual_v2") else listOf("eleven_flash_v2_5", "eleven_multilingual_v2")
            var lastError = ""
            for (model in models) {
                val conn = URL("$BASE/v1/text-to-speech/$voiceId?output_format=pcm_24000").openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 60_000
                    conn.doOutput = true
                    conn.setRequestProperty("xi-api-key", key)
                    conn.setRequestProperty("Content-Type", "application/json")
                    val settings = JSONObject()
                        .put("stability", if (mood in setOf("excited", "laughing", "playful")) 0.35 else 0.5)
                        .put("similarity_boost", 0.85)
                        .put("style", 0.3)
                        .put("use_speaker_boost", true)
                    val body = JSONObject().put("text", text).put("model_id", model).put("voice_settings", settings)
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    if (code == 200) {
                        val pcm = conn.inputStream.use { it.readBytes() }
                        writeWav(out, pcm, 24000)
                        return@withContext true
                    }
                    lastError = explain(code, conn.errorStream?.bufferedReader()?.readText().orEmpty())
                    if (code == 401 || code == 402 || code == 429) break // no point trying another model
                } finally {
                    conn.disconnect()
                }
            }
            throw VoiceException(lastError)
        }

    private fun explain(code: Int, body: String): String {
        val detail = try {
            val d = JSONObject(body).opt("detail")
            when (d) {
                is JSONObject -> d.optString("message", d.toString())
                null -> body
                else -> d.toString()
            }
        } catch (_: Exception) {
            body
        }.take(300)
        return when (code) {
            401 -> "ElevenLabs key ভুল · ElevenLabs key rejected ($detail)"
            402, 403 -> "ElevenLabs প্ল্যানে এই সুবিধা নেই বা credit শেষ · Your ElevenLabs plan doesn't allow this ($detail)"
            429 -> "ElevenLabs-এ অনেক বেশি request, একটু পরে চেষ্টা করুন ($detail)"
            else -> "ElevenLabs error $code: $detail"
        }
    }

    private fun ext(mime: String) = when {
        mime.contains("wav") -> "wav"
        mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
        mime.contains("ogg") -> "ogg"
        else -> "m4a"
    }

    companion object {
        private const val BASE = "https://api.elevenlabs.io"

        fun writeWav(out: File, pcm: ByteArray, rate: Int) {
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(pcm.size)
            out.outputStream().use {
                it.write(h.array())
                it.write(pcm)
            }
        }
    }
}
