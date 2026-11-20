package com.marin.talkingai.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlin.math.max
import kotlin.math.sqrt

/**
 * While she talks, keeps an ear open for *you*: if you start speaking over her,
 * she stops and listens (like a real conversation).
 *
 * Her own voice also reaches the microphone, so it learns how loud her echo is
 * compared with how loud she is speaking right now (echo cancellation helps on
 * phones that have it) and only reacts to sound clearly louder than that echo.
 * The last second of audio is handed over, so your first words aren't lost.
 */
class BargeIn {
    /** How loud she is speaking right now (0..1), e.g. her mouth opening. */
    var herLevel: () -> Float = { 0f }
    /** Called on the main thread with the audio heard so far (16 kHz mono). */
    var onInterrupt: ((ShortArray) -> Unit)? = null
    /** 0 = hard to interrupt … 1 = very easy. */
    @Volatile var sensitivity = 0.6f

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
        // VOICE_COMMUNICATION turns on the phone's echo cancellation where it exists.
        val r = open(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            ?: open(MediaRecorder.AudioSource.VOICE_RECOGNITION)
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
        val frame = ShortArray(rate / 50) // 20 ms
        val ringSize = rate * 12 / 10 // 1.2 s of audio before the interruption
        val ring = ShortArray(ringSize)
        var ringPos = 0
        var ringFull = false
        var frames = 0
        var floor = 120.0
        var echoGain = 0.0 // mic loudness per unit of her loudness
        val herHistory = FloatArray(8) // last 160 ms (her sound reaches the mic a bit later)
        var loudFrames = 0
        try {
            r.startRecording()
            while (running) {
                val n = r.read(frame, 0, frame.size)
                if (n <= 0) break
                var sum = 0.0
                for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val rms = sqrt(sum / n)
                for (i in 0 until n) {
                    ring[ringPos] = frame[i]
                    ringPos = (ringPos + 1) % ringSize
                    if (ringPos == 0) ringFull = true
                }
                frames++
                herHistory[frames % herHistory.size] = herLevel().coerceIn(0f, 1f)
                val her = herHistory.max().toDouble()

                // Room noise: learn from moments when she is silent.
                if (her < 0.05) floor = if (rms < floor) floor * 0.9 + rms * 0.1 else floor * 0.995 + rms * 0.005
                floor = floor.coerceIn(30.0, 3000.0)
                // Her echo: learn mic/her ratio while she's clearly talking (slow to rise,
                // so a few frames of you talking don't teach it that you are "echo").
                if (her > 0.3) {
                    val ratio = max(0.0, rms - floor) / her
                    echoGain = if (ratio < echoGain) echoGain * 0.97 + ratio * 0.03 else echoGain * 0.992 + ratio * 0.008
                }
                if (frames < 40) continue // first 0.8 s: only learn

                val k = 1.0 - 0.5 * sensitivity // 1.0 (hard) … 0.5 (easy)
                val expected = floor + echoGain * her
                val loud = rms > max(floor * (2.2 + 2.0 * k), expected * (1.6 + 1.6 * k)) && rms > 260.0 * k + 120.0
                // ~0.25 s of clear voice (short gaps between syllables are fine).
                loudFrames = if (loud) loudFrames + 1 else max(0, loudFrames - 1)
                if (loudFrames >= 13) {
                    // You are talking: hand over what was heard and let her stop.
                    val count = if (ringFull) ringSize else ringPos
                    val audio = ShortArray(count)
                    if (ringFull) {
                        System.arraycopy(ring, ringPos, audio, 0, ringSize - ringPos)
                        System.arraycopy(ring, 0, audio, ringSize - ringPos, ringPos)
                    } else {
                        System.arraycopy(ring, 0, audio, 0, count)
                    }
                    running = false
                    try { r.stop() } catch (_: Exception) {}
                    try { aec?.release() } catch (_: Exception) {}
                    r.release()
                    rec = null
                    ui.post { onInterrupt?.invoke(audio) }
                    return
                }
            }
        } catch (_: Exception) {
        } finally {
            if (rec != null) {
                try { r.stop() } catch (_: Exception) {}
                try { aec?.release() } catch (_: Exception) {}
                try { r.release() } catch (_: Exception) {}
                rec = null
            }
            running = false
        }
    }
}
