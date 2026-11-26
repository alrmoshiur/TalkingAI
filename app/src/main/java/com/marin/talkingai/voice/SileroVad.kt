package com.marin.talkingai.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * On-device voice activity detection with the Silero VAD model (MIT licence,
 * assets/silero_vad.onnx). A small neural network trained on thousands of hours
 * of speech and noise: it says how likely each 32 ms of sound is human speech,
 * and ignores music, fans, traffic, clatter and bangs far better than simple
 * loudness rules. Runs on the phone; nothing is sent anywhere.
 *
 * One instance per listener (each keeps its own memory of the sound so far).
 */
class SileroVad private constructor(private val env: OrtEnvironment, private val session: OrtSession) {
    /** Speech probability (0..1) of the most recent 32 ms. */
    @Volatile var prob = 0f
        private set

    private val state = FloatArray(2 * 1 * 128)
    private val context = FloatArray(CONTEXT)
    private val buf = FloatArray(CHUNK)
    private var fill = 0
    private val input = FloatArray(CONTEXT + CHUNK)
    @Volatile private var broken = false

    /** Feeds 16 kHz audio; the probability updates every 512 samples. */
    fun feed(frame: ShortArray, n: Int) {
        if (broken) return
        for (i in 0 until n) {
            buf[fill++] = frame[i] / 32768f
            if (fill == CHUNK) {
                run()
                fill = 0
            }
        }
    }

    fun reset() {
        state.fill(0f)
        context.fill(0f)
        fill = 0
        prob = 0f
    }

    private fun run() {
        System.arraycopy(context, 0, input, 0, CONTEXT)
        System.arraycopy(buf, 0, input, CONTEXT, CHUNK)
        try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, (CONTEXT + CHUNK).toLong())).use { x ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { st ->
                    OnnxTensor.createTensor(env, SAMPLE_RATE).use { sr ->
                        session.run(mapOf("input" to x, "state" to st, "sr" to sr)).use { r ->
                            @Suppress("UNCHECKED_CAST")
                            val out = r[0].value as Array<FloatArray>
                            prob = out[0][0]
                            @Suppress("UNCHECKED_CAST")
                            val ns = r[1].value as Array<Array<FloatArray>>
                            var k = 0
                            for (a in ns) for (b in a) for (v in b) state[k++] = v
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            // Never let the detector break listening: fall back to the simple rules.
            broken = true
            prob = 0f
        }
        System.arraycopy(buf, CHUNK - CONTEXT, context, 0, CONTEXT)
    }

    val working: Boolean get() = !broken

    companion object {
        private const val CHUNK = 512
        private const val CONTEXT = 64
        private const val SAMPLE_RATE = 16000L
        @Volatile private var appContext: Context? = null
        @Volatile private var shared: Pair<OrtEnvironment, OrtSession>? = null
        @Volatile private var failed = false

        /** Call once (e.g. when the app starts) so listeners can create detectors. */
        fun install(context: Context) {
            appContext = context.applicationContext
        }

        /** A new detector, or null if the model can't run on this phone. */
        fun create(): SileroVad? {
            if (failed) return null
            val s = shared ?: synchronized(this) {
                shared ?: try {
                    val ctx = appContext ?: return null
                    val bytes = ctx.assets.open("silero_vad.onnx").use { it.readBytes() }
                    val env = OrtEnvironment.getEnvironment()
                    val opts = OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(1)
                        setInterOpNumThreads(1)
                    }
                    (env to env.createSession(bytes, opts)).also { shared = it }
                } catch (e: Throwable) {
                    failed = true
                    return null
                }
            }
            return SileroVad(s.first, s.second)
        }
    }
}
