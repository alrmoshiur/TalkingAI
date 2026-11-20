package com.marin.talkingai.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Listens with the phone's microphone and turns speech into text with
 * Microsoft Azure Speech. Works on every phone, even without Google services.
 * It notices by itself when you start and stop talking, like a phone call.
 */
class CloudEars {
    var key = ""
    var region = "southeastasia"

    /** All callbacks run on the main thread. */
    var onLevel: ((Float) -> Unit)? = null
    var onPartial: ((String) -> Unit)? = null
    var onResult: ((String) -> Unit)? = null
    var onNothing: ((String) -> Unit)? = null
    var onProblem: ((String) -> Unit)? = null
    /** You finished speaking; the words are being understood now. */
    var onRecorded: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ui = Handler(Looper.getMainLooper())
    private var job: Job? = null
    @Volatile private var finishNow = false

    val ready: Boolean get() = key.isNotBlank() && region.isNotBlank()

    /**
     * Starts listening. [preroll] = audio already heard (when you started talking
     * over her), so your first words are kept.
     */
    fun start(language: String, preroll: ShortArray? = null) {
        stop()
        finishNow = false
        job = scope.launch {
            // Let the end of Marin's own voice fade out of the room first.
            if (preroll == null) kotlinx.coroutines.delay(220)
            val pcm = try {
                record(preroll)
            } catch (e: SecurityException) {
                main { onNothing?.invoke("permission") }
                return@launch
            } catch (e: Exception) {
                main { onNothing?.invoke("unavailable") }
                return@launch
            }
            if (!isActive) return@launch
            if (pcm == null) {
                main { onNothing?.invoke("silence") }
                return@launch
            }
            main { onRecorded?.invoke() }
            try {
                // Try the chosen language first; if it wasn't sure, also try the other one
                // and keep whichever the recogniser is more confident about.
                val other = if (language.startsWith("bn")) "en-US" else "bn-BD"
                val first = transcribe(pcm, language)
                val best = if (first == null || first.second < 0.5f) {
                    val second = transcribe(pcm, other)
                    listOfNotNull(first, second).maxByOrNull { it.second }
                } else first
                val text = best?.first
                if (!isActive) return@launch
                if (text.isNullOrBlank()) main { onNothing?.invoke("silence") } else main { onResult?.invoke(text) }
            } catch (e: VoiceException) {
                if (isActive) main { onProblem?.invoke(e.message ?: "Speech error") }
            } catch (e: Exception) {
                if (isActive) main { onNothing?.invoke("network") }
            }
        }
    }

    /** Stop recording now and use what was said so far. */
    fun finish() {
        finishNow = true
    }

    /** Cancel without a result. */
    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }

    /** Records until the speaker pauses. Returns 16 kHz mono PCM, or null if nobody spoke. */
    @SuppressLint("MissingPermission")
    private suspend fun record(preroll: ShortArray? = null): ShortArray? {
        val rate = SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        fun open(source: Int): AudioRecord? {
            val r = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 2, 8192))
            if (r.state == AudioRecord.STATE_INITIALIZED) return r
            r.release()
            return null
        }
        // VOICE_RECOGNITION is tuned for speech; some phones only allow the plain MIC.
        val rec = open(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            ?: open(MediaRecorder.AudioSource.MIC)
            ?: throw IllegalStateException("microphone busy")
        // Phone's own noise suppression (fans, traffic, TV) when it has one.
        val ns = try {
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) android.media.audiofx.NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
        } catch (_: Exception) {
            null
        }
        val frame = ShortArray(rate / 50) // 20 ms
        val out = ShortArray(rate * MAX_SECONDS)
        var len = 0
        var floor = Double.MAX_VALUE
        var peak = 0.0
        var frames = 0
        var speechFrames = 0
        var started = false
        var quiet = 0
        var smooth = 0.0 // loudness smoothed over ~60 ms
        var speechLevel = 0.0 // how loud *your* voice is in this recording
        var spokenFrames = 0
        if (preroll != null && preroll.isNotEmpty()) {
            // Continue an utterance that already began.
            val m = minOf(preroll.size, out.size)
            System.arraycopy(preroll, preroll.size - m, out, 0, m)
            len = m
            started = true
            var quietest = Double.MAX_VALUE
            var i = 0
            while (i + 320 <= m) {
                var s2 = 0.0
                for (j in i until i + 320) s2 += out[j].toDouble() * out[j]
                val r = sqrt(s2 / 320)
                if (r > peak) peak = r
                quietest = minOf(quietest, r)
                i += 320
            }
            floor = quietest.coerceIn(20.0, 600.0)
            speechLevel = peak * 0.5
            frames = 20
        }
        try {
            rec.startRecording()
            while (true) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) break
                var sum = 0.0
                for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val rms = sqrt(sum / n)
                frames++
                // Background noise: the quietest moments of the first 400 ms, then kept
                // up to date (falls fast, rises slowly) so a fan or TV doesn't fool it.
                if (frames <= 20) floor = minOf(floor, max(rms, 18.0))
                else floor = if (rms < floor) floor * 0.85 + rms * 0.15 else minOf(floor * 1.003 + 0.2, floor * 0.995 + rms * 0.005 + 0.2)
                if (rms > peak) peak = rms
                smooth = if (frames == 1) rms else smooth * 0.65 + rms * 0.35
                val threshold = max(floor * 2.0, 120.0)
                val level = (rms / 4000.0).toFloat().coerceIn(0f, 1f)
                if (frames % 2 == 0) ui.post { onLevel?.invoke(level) }

                if (len + n <= out.size) {
                    System.arraycopy(frame, 0, out, len, n)
                    len += n
                }
                if (!started) {
                    speechFrames = if (rms > threshold) speechFrames + 1 else 0
                    if (speechFrames >= 3) started = true
                    // Keep only the last 0.5 s before speech starts.
                    val keep = rate / 2
                    if (!started && len > keep * 2) {
                        System.arraycopy(out, len - keep, out, 0, keep)
                        len = keep
                    }
                    if (!started && frames > NO_SPEECH_FRAMES) break
                } else {
                    // Done as soon as your voice has stopped for a moment. "Quiet" is judged
                    // against how loud *you* were (your voice is much louder than the room),
                    // and a single click or distant sound doesn't restart the wait.
                    if (smooth > threshold) {
                        speechLevel = if (speechLevel == 0.0) smooth else speechLevel * 0.92 + smooth * 0.08
                        spokenFrames++
                    }
                    val quietLevel = max(floor * 1.8, speechLevel * 0.24)
                    quiet = if (smooth < quietLevel) quiet + 1 else max(0, quiet - 4)
                    val needed = if (spokenFrames < 25) END_SILENCE_FRAMES + 10 else END_SILENCE_FRAMES
                    if (quiet >= needed) break
                }
                if (finishNow || len >= out.size || !currentActive()) break
            }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            rec.release()
            ui.post { onLevel?.invoke(0f) }
        }
        // Even if the start wasn't detected, send it when something loud enough was heard.
        if (!started && !finishNow && peak < 300.0) return null
        return normalise(out.copyOf(len), peak)
    }

    /** Boosts quiet recordings so the recogniser hears them clearly (max 8x). */
    private fun normalise(pcm: ShortArray, peakRms: Double): ShortArray {
        var maxAbs = 1
        for (v in pcm) {
            val a = kotlin.math.abs(v.toInt())
            if (a > maxAbs) maxAbs = a
        }
        val gain = (20000.0 / maxAbs).coerceIn(1.0, 8.0)
        if (gain < 1.2) return pcm
        return ShortArray(pcm.size) { i -> (pcm[i] * gain).toInt().coerceIn(-32767, 32767).toShort() }
    }

    private suspend fun currentActive(): Boolean = kotlinx.coroutines.currentCoroutineContext().isActive

    /** Returns the text and the recogniser's confidence (0..1), or null when nothing was understood. */
    private fun transcribe(pcm: ShortArray, language: String): Pair<String, Float>? {
        if (!ready) throw VoiceException("Azure Speech key দেওয়া নেই · Azure key missing")
        val lang = if (language.startsWith("bn")) "bn-IN" else "en-US"
        val url = URL(
            "https://$region.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1" +
                "?language=${URLEncoder.encode(lang, "UTF-8")}&format=detailed&profanity=raw",
        )
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Ocp-Apim-Subscription-Key", key)
            conn.setRequestProperty("Content-Type", "audio/wav; codecs=audio/pcm; samplerate=$SAMPLE_RATE")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(wav(pcm)) }
            val code = conn.responseCode
            if (code == 401 || code == 403) throw VoiceException("Azure key বা region ভুল ($code) · Azure key or region is wrong")
            if (code == 429) throw VoiceException("Azure-এর ফ্রি সীমা শেষ, একটু পরে চেষ্টা করুন (429)")
            if (code != 200) throw VoiceException("Azure speech error $code")
            val body = conn.inputStream.bufferedReader().readText()
            val json = JSONObject(body)
            if (json.optString("RecognitionStatus") != "Success") return null
            val nbest = json.optJSONArray("NBest")
            val top = nbest?.optJSONObject(0)
            val text = (top?.optString("Display") ?: json.optString("DisplayText")).trim()
            if (text.isBlank()) return null
            val conf = top?.optDouble("Confidence", 0.7)?.toFloat() ?: 0.7f
            return text to conf
        } finally {
            conn.disconnect()
        }
    }

    private fun wav(pcm: ShortArray): ByteArray {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { data.putShort(it) }
        val bytes = data.array()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + bytes.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(SAMPLE_RATE); h.putInt(SAMPLE_RATE * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(bytes.size)
        return ByteArrayOutputStream(44 + bytes.size).apply { write(h.array()); write(bytes) }.toByteArray()
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val MAX_SECONDS = 20
        private const val NO_SPEECH_FRAMES = 400 // 8 s with nobody speaking
        private const val END_SILENCE_FRAMES = 38 // ~0.75 s pause = done talking
    }
}
