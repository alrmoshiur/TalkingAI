package com.marin.talkingai.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tells a person talking near the phone apart from background sound.
 *
 * Every 20 ms frame (16 kHz) is checked for what makes speech speech:
 *  - **voicing** – a clear pitch between ~75 and 400 Hz (vowels), found by autocorrelation;
 *  - **speech band** – most energy between 250 and 3800 Hz (fans and traffic rumble lower,
 *    hiss and clatter sit higher);
 *  - **not flat** – speech has formant peaks; steady noise has a flat spectrum;
 *  - **how far above the background** it is (the background level is learned all the time
 *    with a "minimum statistics" tracker, so a fan, AC, rain or a TV in another room
 *    becomes the new normal);
 *  - **syllable rhythm** – the loudness of speech goes up and down 3–8 times a second;
 *    a running machine or music with a steady beat does not look like that.
 * Short bangs (a door, a cup, a clap) are not voiced and too short, so they are ignored.
 */
class SpeechDetector(private val rate: Int = 16000, private val vad: SileroVad? = SileroVad.create()) {
    /** True when the neural voice detector (Silero) is doing the work. */
    val neural: Boolean get() = vad?.working == true
    /** Background level (RMS) the detector currently assumes. */
    var noise = 60.0
        private set
    /** Signal-to-noise of the last frame, in dB. */
    var snrDb = 0.0
        private set
    /** Last frame's speech likelihood 0..1. */
    var score = 0f
        private set
    /** Smoothed speech likelihood (≈ 0.2 s), the value to make decisions on. */
    var smoothScore = 0f
        private set
    var lastVoiced = false
        private set
    var lastRms = 0.0
        private set

    private var frames = 0
    // minimum statistics: minimum over sub-windows of ~0.5 s, keeping the last 4 (~2 s)
    private val mins = DoubleArray(4) { Double.MAX_VALUE }
    private var subMin = Double.MAX_VALUE
    private var subCount = 0
    private var subIndex = 0
    private val prev = ShortArray(rate / 50) // previous frame (for low pitches)
    private val fftN = 512
    private val re = FloatArray(fftN)
    private val im = FloatArray(fftN)
    private val window = FloatArray(fftN) { i -> (0.5 - 0.5 * cos(2.0 * PI * i / (fftN - 1))).toFloat() }
    // loudness envelope (dB) of the last ~1 s, for the syllable-rhythm check
    private val env = FloatArray(50)
    private var envPos = 0

    fun reset(initialNoise: Double = 60.0) {
        frames = 0
        noise = initialNoise
        mins.fill(Double.MAX_VALUE)
        subMin = Double.MAX_VALUE
        subCount = 0
        smoothScore = 0f
        env.fill(0f)
    }

    /** Analyses one 20 ms frame (320 samples at 16 kHz) and returns the speech likelihood 0..1. */
    fun process(frame: ShortArray, n: Int = frame.size): Float {
        var sum = 0.0
        for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
        val rms = sqrt(sum / max(1, n))
        lastRms = rms
        frames++

        // --- background level (minimum statistics, robust to speech on top) ---
        subMin = min(subMin, max(rms, 8.0))
        subCount++
        if (subCount >= 25) {
            mins[subIndex] = subMin
            subIndex = (subIndex + 1) % mins.size
            subMin = Double.MAX_VALUE
            subCount = 0
        }
        val minAll = min(mins.minOrNull() ?: Double.MAX_VALUE, subMin)
        if (frames <= 10) {
            noise = if (frames == 1) max(rms, 8.0) else min(noise, max(rms, 8.0))
        } else if (minAll < Double.MAX_VALUE) {
            // the minimum underestimates the mean noise a little: lift it by ~3 dB
            val target = minAll * 1.4
            noise = if (target < noise) noise * 0.7 + target * 0.3 else noise * 0.97 + target * 0.03
        }
        snrDb = 20.0 * log10(max(rms, 1.0) / max(noise, 1.0))

        // --- loudness rhythm ---
        env[envPos] = snrDb.toFloat()
        envPos = (envPos + 1) % env.size

        // --- neural detector (preferred) ---
        val v = vad
        if (v != null && v.working) {
            v.feed(frame, n)
            val gate = ((snrDb - 3.0) / 9.0).coerceIn(0.0, 1.0)
            score = if (snrDb < 3.0) 0f else (v.prob * gate.coerceAtLeast(0.3)).toFloat()
            lastVoiced = v.prob > 0.5f
            smoothScore = smoothScore * 0.8f + score * 0.2f
            System.arraycopy(frame, 0, prev, 0, min(n, prev.size))
            if (v.working) return score
        }

        if (snrDb < 4.0) {
            // too quiet to be anyone talking to her
            lastVoiced = false
            score = 0f
            smoothScore = smoothScore * 0.85f
            System.arraycopy(frame, 0, prev, 0, min(n, prev.size))
            return score
        }

        // --- voicing (autocorrelation over this + previous frame) ---
        val buf = FloatArray(n + prev.size)
        for (i in prev.indices) buf[i] = prev[i].toFloat()
        for (i in 0 until n) buf[prev.size + i] = frame[i].toFloat()
        System.arraycopy(frame, 0, prev, 0, min(n, prev.size))
        val minLag = rate / 400
        val maxLag = rate / 75
        val len = buf.size - maxLag
        var e0 = 0.0
        for (i in 0 until len) e0 += buf[i].toDouble() * buf[i]
        var best = 0.0
        var lag = minLag
        while (lag <= maxLag) {
            var c = 0.0
            var e1 = 0.0
            for (i in 0 until len) {
                val b = buf[i + lag].toDouble()
                c += buf[i] * b
                e1 += b * b
            }
            val r = if (e0 > 0 && e1 > 0) c / sqrt(e0 * e1) else 0.0
            if (r > best) best = r
            lag += if (lag < 80) 1 else 2
        }
        val voiced = best > 0.55
        lastVoiced = voiced

        // --- spectrum: speech-band share and flatness ---
        re.fill(0f)
        im.fill(0f)
        val start = buf.size - min(buf.size, fftN)
        for (i in 0 until min(buf.size, fftN)) re[i] = buf[start + i] * window[i]
        fft(re, im)
        val binHz = rate.toFloat() / fftN
        var total = 0.0
        var band = 0.0
        var logSum = 0.0
        var linSum = 0.0
        var count = 0
        for (k in 1 until fftN / 2) {
            val p = (re[k] * re[k] + im[k] * im[k]).toDouble() + 1e-6
            total += p
            val hz = k * binHz
            if (hz in 250f..3800f) {
                band += p
                logSum += ln(p)
                linSum += p
                count++
            }
        }
        val bandShare = if (total > 0) band / total else 0.0
        val flatness = if (count > 0 && linSum > 0) exp(logSum / count) / (linSum / count) else 1.0

        // --- syllable rhythm: how much the loudness has been going up and down ---
        var mean = 0f
        for (v in env) mean += v
        mean /= env.size
        var varSum = 0f
        for (v in env) varSum += (v - mean) * (v - mean)
        val swing = sqrt(varSum / env.size) // dB; speech ≈ 6–12, steady noise ≈ 1–3

        // --- combine ---
        var s = 0.0
        s += if (voiced) 0.42 else 0.0
        s += ((bandShare - 0.45) / 0.4).coerceIn(0.0, 1.0) * 0.22
        s += ((0.45 - flatness) / 0.35).coerceIn(0.0, 1.0) * 0.18
        s += ((swing - 3f) / 6f).coerceIn(0f, 1f) * 0.18
        // loudness above the background makes it more believable
        s *= ((snrDb - 4.0) / 10.0).coerceIn(0.25, 1.0)
        score = s.toFloat().coerceIn(0f, 1f)
        smoothScore = smoothScore * 0.8f + score * 0.2f
        return score
    }

    private fun fft(x: FloatArray, y: FloatArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tx = x[i]; x[i] = x[j]; x[j] = tx
                val ty = y[i]; y[i] = y[j]; y[j] = ty
            }
        }
        var size = 2
        while (size <= n) {
            val ang = -2.0 * PI / size
            val wr = cos(ang).toFloat()
            val wi = sin(ang).toFloat()
            var s = 0
            while (s < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until size / 2) {
                    val a = s + k
                    val b = a + size / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                s += size
            }
            size = size shl 1
        }
    }
}
