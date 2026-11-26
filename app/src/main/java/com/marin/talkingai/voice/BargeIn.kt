package com.marin.talkingai.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlin.math.max

/**
 * While she talks, keeps an ear open for *you*: if you start speaking over her,
 * she stops and listens (like a real conversation) — but background sound
 * (TV, music, fan, traffic, a door) and her own voice coming back from the
 * speaker do not stop her.
 *
 * - [SpeechDetector] decides whether the sound is someone talking at all.
 * - Her own echo: it learns how much of her voice (her real output loudness,
 *   [herLevel]) reaches the microphone, and only counts sound clearly louder than
 *   that echo. The phone's echo canceller is used too where it exists.
 * - It must be speech for about a quarter of a second before she stops.
 * The last 1.2 s of audio is handed over, so your first words are not lost.
 */
class BargeIn {
    /** How loud she is coming out of the speaker right now (RMS / full scale). */
    var herLevel: () -> Float = { 0f }
    /** Called on the main thread with the audio heard so far (16 kHz mono). */
    var onInterrupt: ((ShortArray) -> Unit)? = null
    /** 0 = hard to interrupt … 1 = very easy. */
    @Volatile var sensitivity = 0.5f
    /** How loud your voice usually is (dBFS), or null; quieter voices (TV, others) don't interrupt her. */
    @Volatile var userLevelDb: Double? = null

    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var rec: AudioRecord? = null
    private var thread: Thread? = null

    val active: Boolean get() = running

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "barge-in").apply {
            isDaemon = true
            start()
        }
    }

    /** Stops at once and frees the microphone. */
    fun stop() {
        running = false
        try { rec?.stop() } catch (_: Exception) {}
        try { thread?.join(400) } catch (_: Exception) {}
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val rate = CloudEars.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        fun open(source: Int): AudioRecord? = try {
            val r = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 2, 8192))
            if (r.state == AudioRecord.STATE_INITIALIZED) r else {
                r.release()
                null
            }
        } catch (_: Exception) {
            null
        }
        // (Not VOICE_COMMUNICATION: on some phones that switches to "call" audio and makes her quieter.)
        val r = open(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            ?: open(MediaRecorder.AudioSource.MIC)
        if (r == null) {
            running = false
            return
        }
        rec = r
        val aec = try {
            if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                android.media.audiofx.AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true }
            } else null
        } catch (_: Exception) {
            null
        }
        val ns = try {
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                android.media.audiofx.NoiseSuppressor.create(r.audioSessionId)?.apply { enabled = true }
            } else null
        } catch (_: Exception) {
            null
        }
        val det = SpeechDetector(rate)
        val frame = ShortArray(rate / 50) // 20 ms
        val ringSize = rate * 12 / 10 // 1.2 s of audio before the interruption
        val ring = ShortArray(ringSize)
        var ringPos = 0
        var ringFull = false
        var frames = 0
        var echoGain = 0.0 // mic loudness per unit of her output loudness
        var evidence = 0f
        var herFrames = 0 // frames heard while she was talking (for learning her echo)
        var baseDb = Double.NaN // what the mic hears while it isn't you: her echo + the room
        try {
            r.startRecording()
            while (running) {
                val n = r.read(frame, 0, frame.size)
                if (n <= 0) break
                for (i in 0 until n) {
                    ring[ringPos] = frame[i]
                    ringPos = (ringPos + 1) % ringSize
                    if (ringPos == 0) ringFull = true
                }
                frames++
                val speech = det.process(frame, n)
                val rms = det.lastRms
                val her = herLevel().toDouble().coerceAtLeast(0.0)
                val above = max(0.0, rms - det.noise)
                val db = 20.0 * kotlin.math.log10(max(rms, 1.0) / 32768.0)

                val k = 1.0 - sensitivity.coerceIn(0f, 1f) // 1 = hard … 0 = easy
                val expectedEcho = echoGain * her
                // You: speech, clearly louder than her echo, clearly above the room,
                // close to the phone, and louder than what the mic hears while she talks.
                val louderThanEcho = above > expectedEcho * (1.7 + 1.6 * k) + det.noise * 0.3
                val aboveRoom = det.snrDb > 9.0 + 7.0 * k
                val near = userLevelDb
                val close = near == null || db > near - (CloudEars.NEAR_MARGIN_DB - 3.0)
                val candidate = speech > (0.5f + 0.2f * k.toFloat()) && louderThanEcho && aboveRoom && close
                val aboveBase = baseDb.isNaN() || db > baseDb + 3.0 + 3.0 * k
                val you = candidate && aboveBase

                // Learn only from moments that are clearly not you: how much of her voice
                // reaches the mic (fast at first, then slowly), and the usual level.
                if (!candidate) {
                    if (her > 0.01) {
                        herFrames++
                        val up = if (herFrames < 75) 0.03 else 0.008
                        val ratio = above / her
                        echoGain = if (ratio < echoGain) echoGain * 0.96 + ratio * 0.04 else echoGain * (1 - up) + ratio * up
                    }
                    baseDb = if (baseDb.isNaN()) db else if (db > baseDb) baseDb * 0.9 + db * 0.1 else baseDb * 0.99 + db * 0.01
                }
                // first 0.7 s, and her first second of speech: only learn
                if (frames < 35 || (herFrames < 50 && frames < 150)) continue

                // Evidence builds up while you talk and fades in pauses (between syllables is fine).
                evidence = if (you) evidence + 1f else max(0f, evidence - 0.6f)
                if (evidence >= 12f + 6f * k.toFloat()) { // ~0.25–0.4 s of your voice
                    val count = if (ringFull) ringSize else ringPos
                    val audio = ShortArray(count)
                    if (ringFull) {
                        System.arraycopy(ring, ringPos, audio, 0, ringSize - ringPos)
                        System.arraycopy(ring, 0, audio, ringSize - ringPos, ringPos)
                    } else {
                        System.arraycopy(ring, 0, audio, 0, count)
                    }
                    running = false
                    release(r, aec, ns)
                    ui.post { onInterrupt?.invoke(audio) }
                    return
                }
            }
        } catch (_: Exception) {
        } finally {
            if (rec != null) release(r, aec, ns)
            running = false
        }
    }

    private fun release(r: AudioRecord, aec: android.media.audiofx.AudioEffect?, ns: android.media.audiofx.AudioEffect?) {
        try { r.stop() } catch (_: Exception) {}
        try { aec?.release() } catch (_: Exception) {}
        try { ns?.release() } catch (_: Exception) {}
        try { r.release() } catch (_: Exception) {}
        rec = null
    }
}
