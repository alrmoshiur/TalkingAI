package com.marin.talkingai.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One spoken sentence: its PCM audio plus a mouth track computed from the sound
 * itself (loudness = how open the mouth is, noisiness = wide "e/s" vs round "o/a").
 * Because the mouth is driven by the real audio, the lips follow every syllable.
 */
class WavClip(
    val text: String,
    val pcm: ShortArray,
    val sampleRate: Int,
    val channels: Int,
    val open: FloatArray,
    val wide: FloatArray,
    /** Real loudness (RMS / full scale) every 10 ms, so her own echo can be recognised. */
    val loud: FloatArray = FloatArray(0),
) {
    /** Her loudness over the last [backMs] before [frame] (her sound reaches the mic a bit later). */
    fun loudnessBefore(frame: Int, backMs: Int = 250): Float {
        if (loud.isEmpty()) return 0f
        val i = (frame.toLong() * STEPS_PER_SECOND / sampleRate).toInt()
        val from = (i - backMs * STEPS_PER_SECOND / 1000).coerceAtLeast(0)
        val to = i.coerceAtMost(loud.lastIndex)
        var m = 0f
        for (k in from..to) if (loud[k] > m) m = loud[k]
        return m
    }

    val frames: Int get() = pcm.size / channels

    /** True when the engine produced (almost) nothing audible. */
    val isSilent: Boolean
        get() {
            if (frames < sampleRate / 8) return true
            var peak = 0
            var i = 0
            while (i < pcm.size) {
                val v = kotlin.math.abs(pcm[i].toInt())
                if (v > peak) peak = v
                i += 7
            }
            return peak < 250
        }

    /** Mouth values at a playback position (in audio frames). */
    fun mouthAt(frame: Int): Pair<Float, Float> {
        if (open.isEmpty()) return 0f to 0f
        val i = (frame.toLong() * STEPS_PER_SECOND / sampleRate).toInt().coerceIn(0, open.lastIndex)
        return open[i] to wide[i]
    }

    companion object {
        const val STEPS_PER_SECOND = 100

        fun read(file: File, text: String): WavClip? {
            val bytes = try { file.readBytes() } catch (e: Exception) { return null }
            if (bytes.size < 44 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var channels = 1
            var rate = 24000
            var bits = 16
            var dataStart = -1
            var dataLen = 0
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4)
                val len = bb.getInt(pos + 4)
                val body = pos + 8
                if (id == "fmt ") {
                    channels = bb.getShort(body + 2).toInt().coerceAtLeast(1)
                    rate = bb.getInt(body + 4)
                    bits = bb.getShort(body + 14).toInt()
                } else if (id == "data") {
                    dataStart = body
                    // Some engines leave the size unset while streaming.
                    dataLen = if (len <= 0 || body + len > bytes.size) bytes.size - body else len
                    break
                }
                if (len < 0) break
                pos = body + len + (len and 1)
            }
            if (dataStart < 0 || bits != 16 || rate <= 0) return null
            val count = dataLen / 2
            val pcm = ShortArray(count)
            bb.position(dataStart)
            bb.asShortBuffer().get(pcm, 0, count.coerceAtMost(bb.asShortBuffer().remaining()))
            return analyse(text, pcm, rate, channels)
        }

        private fun analyse(text: String, pcm: ShortArray, rate: Int, channels: Int): WavClip {
            val hop = (rate / STEPS_PER_SECOND) * channels
            val n = (pcm.size + hop - 1) / hop
            val rms = FloatArray(n)
            val zcr = FloatArray(n)
            for (i in 0 until n) {
                val s = i * hop
                val e = minOf(pcm.size, s + hop)
                var sum = 0.0
                var cross = 0
                var prev = 0
                var j = s
                while (j < e) {
                    val v = pcm[j].toInt()
                    sum += v.toDouble() * v
                    if ((v >= 0) != (prev >= 0)) cross++
                    prev = v
                    j += channels
                }
                val len = ((e - s) / channels).coerceAtLeast(1)
                rms[i] = sqrt(sum / len).toFloat()
                zcr[i] = cross.toFloat() / len
            }
            val sorted = rms.filter { it > 50f }.sorted()
            val ref = if (sorted.isEmpty()) 1f else sorted[(sorted.size * 0.92).toInt().coerceAtMost(sorted.lastIndex)]
            val open = FloatArray(n) { i ->
                val v = (rms[i] / ref).coerceIn(0f, 1.2f)
                if (v < 0.12f) 0f else ((v - 0.12f) / 0.88f).coerceIn(0f, 1f).pow(0.75f)
            }
            val wide = FloatArray(n) { i -> ((zcr[i] - 0.04f) / 0.16f).coerceIn(0f, 1f) }
            // Light smoothing so the mouth doesn't jitter.
            val sOpen = smooth(open)
            val sWide = smooth(smooth(wide))
            val loud = FloatArray(n) { i -> (rms[i] / 32768f).coerceIn(0f, 1f) }
            return WavClip(text, pcm, rate, channels, sOpen, sWide, loud)
        }

        private fun smooth(a: FloatArray): FloatArray = FloatArray(a.size) { i ->
            val p = a[(i - 1).coerceAtLeast(0)]
            val q = a[(i + 1).coerceAtMost(a.lastIndex)]
            (p + 2 * a[i] + q) / 4f
        }
    }
}
