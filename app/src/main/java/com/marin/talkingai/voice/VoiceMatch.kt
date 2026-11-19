package com.marin.talkingai.voice

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "Voice Match": free, on-phone voice shaping.
 *
 * From a recording of the user it measures
 *  - the typical pitch of the voice (median F0),
 *  - the long-term average spectrum (tone colour, ~24 bands),
 * and then reshapes each synthesised sentence so its pitch, formants (the
 * "size" of the voice) and tone colour match. It is not a perfect copy of a
 * voice — that needs large neural models — but it makes the character sound
 * like the same kind of voice.
 */
class VoiceProfile(
    val f0: Float,
    val ltas: FloatArray,
    /** Syllables per second (0 = unknown). */
    val rate: Float = 0f,
    /** 0..1: how good the recording was for measuring the voice. */
    val quality: Float = 1f,
    /** Seconds of clear speech that were measured. */
    val speechSeconds: Float = 0f,
    /** Base voices chosen for this voice ("engine|voiceName"), per language. */
    val baseBn: String = "",
    val baseEn: String = "",
) {
    fun withBases(bn: String, en: String) = VoiceProfile(f0, ltas, rate, quality, speechSeconds, bn, en)

    fun toJson(): String = JSONObject().put("f0", f0.toDouble())
        .put("ltas", JSONArray().apply { ltas.forEach { put(it.toDouble()) } })
        .put("rate", rate.toDouble())
        .put("quality", quality.toDouble())
        .put("speech", speechSeconds.toDouble())
        .put("baseBn", baseBn)
        .put("baseEn", baseEn)
        .toString()

    companion object {
        fun fromJson(s: String): VoiceProfile? = try {
            val o = JSONObject(s)
            val a = o.getJSONArray("ltas")
            VoiceProfile(
                o.getDouble("f0").toFloat(),
                FloatArray(a.length()) { a.getDouble(it).toFloat() },
                o.optDouble("rate", 0.0).toFloat(),
                o.optDouble("quality", 1.0).toFloat(),
                o.optDouble("speech", 0.0).toFloat(),
                o.optString("baseBn"),
                o.optString("baseEn"),
            )
        } catch (e: Exception) {
            null
        }
    }
}

object VoiceMatch {
    const val ANALYSIS_RATE = 16000
    private const val FFT = 512
    private const val BANDS = 24
    private const val F_LO = 90.0
    private const val F_HI = 7200.0

    /** Centre frequency of each tone-colour band (log spaced). */
    private val bandCentres = DoubleArray(BANDS) { F_LO * (F_HI / F_LO).pow((it + 0.5) / BANDS) }

    // ------------------------------------------------------------------ decoding

    /** Decodes any audio/video file (MP3, M4A, MP4, WAV…) to mono floats. Max [maxSeconds]. */
    fun decode(context: Context, uri: Uri, maxSeconds: Int = 90): Pair<FloatArray, Int>? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val out = ArrayList<FloatArray>()
            var total = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > maxSeconds * 1_000_000L) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bb = buf.slice().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val frames: FloatArray
                        if (floatPcm) {
                            val fb = bb.asFloatBuffer()
                            val n = fb.remaining() / channels
                            frames = FloatArray(n) { k ->
                                var s = 0f
                                for (c in 0 until channels) s += fb.get(k * channels + c)
                                s / channels
                            }
                        } else {
                            val sb = bb.asShortBuffer()
                            val n = sb.remaining() / channels
                            frames = FloatArray(n) { k ->
                                var s = 0f
                                for (c in 0 until channels) s += sb.get(k * channels + c) / 32768f
                                s / channels
                            }
                        }
                        out += frames
                        total += frames.size
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            codec.stop()
            codec.release()
            val all = FloatArray(total)
            var p = 0
            for (a in out) {
                System.arraycopy(a, 0, all, p, a.size)
                p += a.size
            }
            return all to rate
        } catch (e: Exception) {
            return null
        } finally {
            ex.release()
        }
    }

    // ------------------------------------------------------------------ analysis

    /** Measures a voice from a recording. Returns null when there isn't enough clear speech. */
    fun analyse(samples: FloatArray, rate: Int): VoiceProfile? {
        val x = resample(samples, rate, ANALYSIS_RATE)
        val f0 = medianF0(x) ?: return null
        val ltas = ltas(x) ?: return null
        val (syl, speechSec, snr) = rhythm(x)
        // Quality: enough speech (15 s+) and a quiet background (25 dB+) score best.
        val q = (0.5f * (speechSec / 15f).coerceIn(0f, 1f) + 0.5f * ((snr - 10f) / 20f).coerceIn(0f, 1f))
        return VoiceProfile(f0, ltas, syl, q, speechSec)
    }

    /**
     * Speaking speed (syllable-like peaks per second of speech), seconds of
     * speech, and signal-to-noise ratio in dB.
     */
    fun rhythm(x16k: FloatArray): Triple<Float, Float, Float> {
        val hop = ANALYSIS_RATE / 100 // 10 ms
        val n = x16k.size / hop
        if (n < 50) return Triple(0f, 0f, 0f)
        val db = FloatArray(n)
        for (i in 0 until n) {
            var s = 0.0
            for (j in i * hop until (i + 1) * hop) s += x16k[j] * x16k[j]
            db[i] = (10 * log10(s / hop + 1e-10)).toFloat()
        }
        // Smooth over 50 ms.
        val sm = FloatArray(n) { i ->
            var s = 0f
            var c = 0
            for (j in i - 2..i + 2) if (j in 0 until n) {
                s += db[j]
                c++
            }
            s / c
        }
        val sorted = sm.sorted()
        val noise = sorted[(n * 0.1).toInt()]
        val loud = sorted[(n * 0.95).toInt().coerceAtMost(n - 1)]
        val gate = max(noise + 8f, loud - 30f)
        var active = 0
        var peaks = 0
        var last = -100
        for (i in 0 until n) {
            if (sm[i] < gate) continue
            active++
            if (i < 3 || i >= n - 3) continue
            var isPeak = true
            for (j in i - 3..i + 3) if (j != i && sm[j] > sm[i]) isPeak = false
            if (!isPeak || i - last < 12) continue
            var lo = sm[i]
            for (j in max(0, i - 10)..min(n - 1, i + 10)) lo = min(lo, sm[j])
            if (sm[i] - lo > 3.5f) {
                peaks++
                last = i
            }
        }
        val speechSec = active / 100f
        val rate = if (speechSec > 2f) peaks / speechSec else 0f
        return Triple(rate, speechSec, loud - noise)
    }

    /**
     * How far apart two voices are (lower = closer): pitch difference counts
     * most, then voice size (formants), then tone colour.
     */
    fun distance(user: VoiceProfile, base: VoiceProfile): Double {
        val alpha = bestAlpha(user, base)
        val pitch = abs(ln(user.f0.toDouble() / base.f0)) / ln(2.0)
        val warped = warp(base.ltas, alpha)
        var tone = 0.0
        for (b in 2 until BANDS - 1) tone += (warped[b] - user.ltas[b]).toDouble().pow(2)
        tone = sqrt(tone / (BANDS - 3))
        return 3.0 * pitch + 2.0 * abs(ln(alpha)) + 0.06 * tone
    }

    /** Median pitch of the voiced parts (YIN), using up to 40 s of audio. */
    fun medianF0(x16k: FloatArray): Float? {
        val sr = 8000
        val x = resample(x16k, ANALYSIS_RATE, sr)
        val n = min(x.size, sr * 40)
        val w = 320 // 40 ms
        val hop = 160
        val minLag = sr / 450
        val maxLag = sr / 60
        val d = FloatArray(maxLag + 1)
        val found = ArrayList<Float>()
        var energyRef = 0.0
        run {
            var e = 0.0
            for (i in 0 until n) e += x[i] * x[i]
            energyRef = e / max(1, n)
        }
        var start = 0
        while (start + w + maxLag < n) {
            var e = 0.0
            for (i in start until start + w) e += x[i] * x[i]
            if (e / w > energyRef * 0.3) {
                for (lag in 1..maxLag) {
                    var s = 0f
                    for (i in start until start + w) {
                        val v = x[i] - x[i + lag]
                        s += v * v
                    }
                    d[lag] = s
                }
                // Cumulative mean normalised difference.
                var run = 0f
                var best = -1
                for (lag in 1..maxLag) {
                    run += d[lag]
                    val cm = if (run > 0f) d[lag] * lag / run else 1f
                    d[lag] = cm
                }
                for (lag in minLag..maxLag) {
                    if (d[lag] < 0.15f) {
                        var l = lag
                        while (l + 1 <= maxLag && d[l + 1] < d[l]) l++
                        best = l
                        break
                    }
                }
                if (best > 0) found += sr.toFloat() / best
            }
            start += hop
        }
        if (found.size < 20) return null
        found.sort()
        return found[found.size / 2]
    }

    /** Long-term average spectrum of the louder frames, in dB per band. */
    fun ltas(x16k: FloatArray): FloatArray? {
        val hop = FFT / 2
        val win = hann(FFT)
        val power = DoubleArray(FFT / 2 + 1)
        var used = 0
        var energyRef = 0.0
        for (v in x16k) energyRef += v * v
        energyRef /= max(1, x16k.size)
        val re = DoubleArray(FFT)
        val im = DoubleArray(FFT)
        var start = 0
        while (start + FFT < x16k.size) {
            var e = 0.0
            for (i in 0 until FFT) e += x16k[start + i] * x16k[start + i]
            if (e / FFT > energyRef * 0.5) {
                for (i in 0 until FFT) {
                    re[i] = x16k[start + i] * win[i]
                    im[i] = 0.0
                }
                fft(re, im)
                for (k in 0..FFT / 2) power[k] += re[k] * re[k] + im[k] * im[k]
                used++
            }
            start += hop
        }
        if (used < 10) return null
        return toBands(power, ANALYSIS_RATE)
    }

    private fun toBands(power: DoubleArray, sr: Int): FloatArray {
        val binHz = sr.toDouble() / FFT
        val out = FloatArray(BANDS)
        for (b in 0 until BANDS) {
            val lo = F_LO * (F_HI / F_LO).pow(b.toDouble() / BANDS)
            val hi = F_LO * (F_HI / F_LO).pow((b + 1.0) / BANDS)
            var s = 0.0
            var c = 0
            var k = max(1, (lo / binHz).toInt())
            while (k * binHz < hi && k < power.size) {
                s += power[k]
                c++
                k++
            }
            if (c == 0) s = power[min(power.size - 1, (lo / binHz).roundToInt())] else s /= c
            out[b] = (10 * log10(s + 1e-12)).toFloat()
        }
        val mean = out.average().toFloat()
        for (b in 0 until BANDS) out[b] -= mean
        return out
    }

    /** The band curve as it would look if the voice were scaled by [alpha]. */
    internal fun warp(l: FloatArray, alpha: Double): FloatArray {
        val out = FloatArray(BANDS)
        val step = ln(F_HI / F_LO) / BANDS
        for (b in 0 until BANDS) {
            val f = bandCentres[b] / alpha
            val pos = (ln(f / F_LO) / step - 0.5).coerceIn(0.0, BANDS - 1.0)
            val i = pos.toInt().coerceAtMost(BANDS - 2)
            val t = (pos - i).toFloat()
            out[b] = l[i] * (1 - t) + l[i + 1] * t
        }
        val mean = out.average().toFloat()
        for (b in 0 until BANDS) out[b] -= mean
        return out
    }

    /** How much to scale the voice "size" (formants) so it fits the user's voice. */
    fun bestAlpha(user: VoiceProfile, tts: VoiceProfile): Double {
        var best = 1.0
        var bestScore = Double.NEGATIVE_INFINITY
        var a = 0.78
        while (a <= 1.28) {
            val w = warp(tts.ltas, a)
            var s = 0.0
            for (b in 2 until BANDS - 1) s -= (w[b] - user.ltas[b]).toDouble().pow(2)
            s -= 40.0 * ln(a).pow(2) // prefer small changes
            if (s > bestScore) {
                bestScore = s
                best = a
            }
            a += 0.01
        }
        // Lean a little towards no change: the estimate is never perfect.
        return 1.0 + 0.8 * (best - 1.0)
    }

    /** Per-band gain (dB) that gives the warped TTS voice the user's tone colour. */
    fun eqGains(user: VoiceProfile, tts: VoiceProfile, alpha: Double): FloatArray {
        val w = warp(tts.ltas, alpha)
        val g = FloatArray(BANDS) { (user.ltas[it] - w[it]).coerceIn(-9f, 9f) }
        // Smooth across neighbouring bands.
        return FloatArray(BANDS) { b ->
            val a = g[max(0, b - 1)]
            val c = g[min(BANDS - 1, b + 1)]
            (a + 2 * g[b] + c) / 4f * 0.8f
        }
    }

    // ------------------------------------------------------------------ processing

    /**
     * Reshapes [pcm]: formants scaled by [alpha] (resample + WSOLA, which keeps
     * the pitch and duration), then tone-colour EQ with [gainsDb].
     */
    fun process(pcm: ShortArray, rate: Int, alpha: Double, gainsDb: FloatArray?): ShortArray {
        var x = FloatArray(pcm.size) { pcm[it] / 32768f }
        if (abs(alpha - 1.0) > 0.02) {
            // 1) Resample: raises/lowers pitch AND formants by alpha, length / alpha.
            val n = (x.size / alpha).toInt()
            val y = FloatArray(n) { i ->
                val p = i * alpha
                val k = p.toInt()
                val t = (p - k).toFloat()
                val a = x[min(k, x.size - 1)]
                val b = x[min(k + 1, x.size - 1)]
                a + (b - a) * t
            }
            // 2) WSOLA back to the original length: pitch stays, formants stay shifted.
            x = wsola(y, rate, alpha)
            // (The TTS engine was asked for pitch / alpha, so the final pitch is right.)
        }
        if (gainsDb != null) x = equalise(x, rate, gainsDb)
        var peak = 1e-6f
        for (v in x) peak = max(peak, abs(v))
        val g = min(0.92f / peak, 4f)
        return ShortArray(x.size) { (x[it] * g * 32767f).roundToInt().coerceIn(-32767, 32767).toShort() }
    }

    /** Time-stretch by [factor] (output longer when > 1) without changing pitch. */
    private fun wsola(x: FloatArray, rate: Int, factor: Double): FloatArray {
        val n = (rate * 0.03).toInt().let { if (it % 2 == 1) it + 1 else it } // 30 ms
        val hs = n / 2
        val ha = hs / factor
        val tol = (rate * 0.008).toInt()
        val win = hann(n).map { it.toFloat() }.toFloatArray()
        val outLen = (x.size * factor).toInt() + n
        val out = FloatArray(outLen)
        val norm = FloatArray(outLen)
        var prev = 0
        var k = 0
        while (true) {
            val nominal = (k * ha).toInt()
            if (nominal + n + tol >= x.size) break
            var pos = nominal
            if (k > 0) {
                // Find the offset that continues the previous piece most smoothly.
                val target = prev + hs
                var best = Double.NEGATIVE_INFINITY
                for (d in -tol..tol) {
                    val c = nominal + d
                    if (c < 0 || c + n >= x.size || target + n >= x.size) continue
                    var s = 0.0
                    var j = 0
                    while (j < hs) {
                        s += x[c + j] * x[target + j]
                        j += 2
                    }
                    if (s > best) {
                        best = s
                        pos = c
                    }
                }
            }
            val o = k * hs
            if (o + n >= outLen) break
            for (j in 0 until n) {
                out[o + j] += x[pos + j] * win[j]
                norm[o + j] += win[j]
            }
            prev = pos
            k++
        }
        val len = min(outLen, (x.size * factor).toInt())
        return FloatArray(len) { if (norm[it] > 1e-3f) out[it] / norm[it] else 0f }
    }

    /** Applies the band gains with a short-time Fourier filter. */
    private fun equalise(x: FloatArray, rate: Int, gainsDb: FloatArray): FloatArray {
        val n = FFT
        val hop = n / 4
        val win = hann(n)
        val binHz = rate.toDouble() / n
        val step = ln(F_HI / F_LO) / BANDS
        val gain = DoubleArray(n / 2 + 1) { k ->
            val f = max(k * binHz, F_LO)
            val pos = (ln(f / F_LO) / step - 0.5).coerceIn(0.0, BANDS - 1.0)
            val i = pos.toInt().coerceAtMost(BANDS - 2)
            val t = pos - i
            val db = gainsDb[i] * (1 - t) + gainsDb[i + 1] * t
            10.0.pow(db / 20.0)
        }
        val out = FloatArray(x.size + n)
        val norm = FloatArray(x.size + n)
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        var start = -n / 2
        while (start < x.size) {
            for (i in 0 until n) {
                val idx = start + i
                re[i] = if (idx in x.indices) x[idx] * win[i] else 0.0
                im[i] = 0.0
            }
            fft(re, im)
            for (k in 0..n / 2) {
                re[k] *= gain[k]
                im[k] *= gain[k]
                if (k in 1 until n / 2) {
                    re[n - k] = re[k]
                    im[n - k] = -im[k]
                }
            }
            ifft(re, im)
            for (i in 0 until n) {
                val idx = start + i
                if (idx in x.indices) {
                    out[idx] += (re[i] * win[i]).toFloat()
                    norm[idx] += (win[i] * win[i]).toFloat()
                }
            }
            start += hop
        }
        return FloatArray(x.size) { if (norm[it] > 1e-4f) out[it] / norm[it] else 0f }
    }

    // ------------------------------------------------------------------ helpers

    fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return x
        val ratio = from.toDouble() / to
        // Simple anti-aliasing when going down: average neighbours.
        val src = if (ratio > 1.5) {
            val r = ratio.toInt()
            FloatArray(x.size) { i ->
                var s = 0f
                var c = 0
                for (j in i - r / 2..i + r / 2) if (j in x.indices) {
                    s += x[j]
                    c++
                }
                s / max(1, c)
            }
        } else x
        val n = (x.size / ratio).toInt()
        return FloatArray(n) { i ->
            val p = i * ratio
            val k = p.toInt()
            val t = (p - k).toFloat()
            val a = src[min(k, src.size - 1)]
            val b = src[min(k + 1, src.size - 1)]
            a + (b - a) * t
        }
    }

    private fun hann(n: Int) = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }

    /** In-place radix-2 FFT. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]
                    val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr
                    im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr
                    im[i + k + len / 2] = ui - vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun ifft(re: DoubleArray, im: DoubleArray) {
        for (i in im.indices) im[i] = -im[i]
        fft(re, im)
        val n = re.size.toDouble()
        for (i in re.indices) {
            re[i] /= n
            im[i] = -im[i] / n
        }
    }
}
