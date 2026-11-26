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
     * How loud *your* voice usually is at the microphone (dBFS), learned from your
     * earlier sentences; null = not known yet. Voices much quieter than this (a TV,
     * people further away) are not taken as you talking.
     */
    @Volatile var userLevelDb: Double? = null
    /** Loudness of your voice in the last recording (dBFS), for learning [userLevelDb]. */
    @Volatile var lastLevelDb: Double? = null
        private set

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
        val det = SpeechDetector(rate)
        val frame = ShortArray(rate / 50) // 20 ms
        val out = ShortArray(rate * MAX_SECONDS)
        var len = 0
        var peak = 0.0
        var frames = 0
        var started = false
        var startEvidence = 0f
        var speechFrames = 0 // frames that really sounded like speech
        var sinceSpeech = 0 // frames since the last speech-like frame
        val levels = ArrayList<Double>()
        val near = userLevelDb
        if (preroll != null && preroll.isNotEmpty()) {
            // Continue an utterance that already began (you talked over her).
            val m = minOf(preroll.size, out.size)
            System.arraycopy(preroll, preroll.size - m, out, 0, m)
            len = m
            started = true
            speechFrames = 15
            // let the detector learn the room from what was heard
            var i = 0
            val f2 = ShortArray(rate / 50)
            while (i + f2.size <= m) {
                System.arraycopy(out, i, f2, 0, f2.size)
                det.process(f2)
                if (det.lastRms > peak) peak = det.lastRms
                i += f2.size
            }
        }
        try {
            rec.startRecording()
            while (true) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) break
                frames++
                val sp = det.process(frame, n)
                val rms = det.lastRms
                if (rms > peak) peak = rms
                val level = (rms / 4000.0).toFloat().coerceIn(0f, 1f)
                if (frames % 2 == 0) ui.post { onLevel?.invoke(level) }

                if (len + n <= out.size) {
                    System.arraycopy(frame, 0, out, len, n)
                    len += n
                }
                val db = 20.0 * kotlin.math.log10(kotlin.math.max(rms, 1.0) / 32768.0)
                val close = near == null || db > near - NEAR_MARGIN_DB
                val isSpeech = sp > SPEECH_SCORE && det.snrDb > START_SNR_DB && close
                if (!started) {
                    // Start only on real speech (background noise, music or a bang don't count).
                    startEvidence = if (isSpeech) startEvidence + 1f else max(0f, startEvidence - 0.5f)
                    if (startEvidence >= START_FRAMES) {
                        started = true
                        speechFrames = startEvidence.toInt()
                        sinceSpeech = 0
                    }
                    // Keep only the last 0.6 s before speech starts.
                    val keep = rate * 6 / 10
                    if (!started && len > keep * 2) {
                        System.arraycopy(out, len - keep, out, 0, keep)
                        len = keep
                    }
                    if (!started && frames > NO_SPEECH_FRAMES) break
                } else {
                    // Done as soon as you stop speaking. Background sound isn't speech, so a
                    // fan, TV in the distance or traffic doesn't keep her listening.
                    if (sp > END_SCORE && det.snrDb > END_SNR_DB && close) {
                        speechFrames++
                        sinceSpeech = 0
                        if (sp > SPEECH_SCORE) levels.add(db)
                    } else {
                        sinceSpeech++
                    }
                    val needed = if (speechFrames < 25) END_SILENCE_FRAMES + 8 else END_SILENCE_FRAMES
                    if (sinceSpeech >= needed) break
                }
                if (finishNow || len >= out.size || !currentActive()) break
            }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            rec.release()
            ui.post { onLevel?.invoke(0f) }
        }
        lastLevelDb = if (levels.size >= 10) levels.sorted()[levels.size / 2] else null
        // Too little real speech (a cough, a word from the TV): nothing to send.
        if (!finishNow && speechFrames < MIN_SPEECH_FRAMES) return null
        if (finishNow && len < rate / 4) return null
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
        private const val END_SILENCE_FRAMES = 36 // ~0.7 s without speech = done talking
        private const val SPEECH_SCORE = 0.55f
        /** A voice this much quieter than yours is treated as background (TV, other people). */
        const val NEAR_MARGIN_DB = 12.0
        private const val END_SCORE = 0.35f
        private const val START_SNR_DB = 8.0
        private const val END_SNR_DB = 5.0
        private const val START_FRAMES = 5f // ~0.1 s of clear speech to start
        private const val MIN_SPEECH_FRAMES = 12 // at least ~0.25 s of speech in total
    }
}
