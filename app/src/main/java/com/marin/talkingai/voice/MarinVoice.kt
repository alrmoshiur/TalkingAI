package com.marin.talkingai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Marin's voice: synthesises each sentence (phone TTS or Azure neural voice),
 * plays it, and exposes the live mouth shape so the face can lip-sync to it.
 * If file playback fails on a phone, the sentence is spoken directly by the
 * engine instead (with an approximate mouth), so she is never silent.
 */
class MarinVoice(context: Context) {
    val phone = PhoneSynth(context)
    val azure = AzureSynth()
    var useAzure = false
    val eleven = ElevenLabs()
    /** The user's own (cloned) voice for the current character, or "". */
    var customVoiceId = ""
    private val useCustom: Boolean get() = customVoiceId.isNotBlank() && eleven.ready
    /** Voice Match profiles of the user's own voices (id → profile). */
    @Volatile var localProfiles: Map<String, VoiceProfile> = emptyMap()
    /** How each built-in voice sounds before matching (measured once per session). */
    private val calibration = java.util.concurrent.ConcurrentHashMap<String, VoiceProfile>()

    /** Voice used by the reply being spoken right now (fixed when it starts). */
    @Volatile private var activeVoiceId = ""

    /** Called on the main thread. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null
    var onSentence: ((String) -> Unit)? = null
    var onVoiceError: ((String) -> Unit)? = null
    /** Text that could not be spoken at all (so the app can show it instead). */
    var onUnspoken: ((String) -> Unit)? = null

    private val cacheDir = File(context.cacheDir, "voice").apply { mkdirs() }
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            CoroutineScope(Dispatchers.Main).launch { onVoiceError?.invoke("Voice error: ${e.javaClass.simpleName} ${e.message ?: ""}") }
        },
    )
    private var job: Job? = null

    @Volatile private var track: AudioTrack? = null
    @Volatile private var clip: WavClip? = null
    @Volatile private var generation = 0
    /** After one failure, skip file playback for this session and speak directly. */
    @Volatile private var filePlaybackBroken = false
    private var warnedMissingBangla = false

    /** Current mouth opening (0..1) and width (0 = round, 1 = wide). Safe to call every frame. */
    fun mouth(): Pair<Float, Float> {
        val t = track
        val c = clip
        if (t != null && c != null) {
            val head = try { t.playbackHeadPosition } catch (e: Exception) { return 0f to 0f }
            // A little look-ahead looks more natural (the eye expects lips slightly before sound).
            return c.mouthAt(head + c.sampleRate / 25)
        }
        if (phone.directSpeaking) {
            val now = SystemClock.elapsedRealtime()
            val sec = now / 1000f
            val syllable = 0.5f + 0.5f * sin(sec * 2f * PI.toFloat() * 4.3f)
            val wobble = 0.5f + 0.5f * sin(sec * 2f * PI.toFloat() * 1.7f + 1f)
            val inWord = !phone.gotWordEvents || now - phone.lastWordAt < 380
            val open = if (inWord) 0.18f + 0.62f * syllable * (0.6f + 0.4f * wobble) else 0.05f
            return open to (0.25f + 0.5f * wobble)
        }
        return 0f to 0f
    }

    val isSpeaking: Boolean get() = job?.isActive == true

    private class Item(val text: String, val bangla: Boolean, val clip: WavClip?, val mood: String? = null)

    /** Called on the main thread when the reply's mood changes while she talks. */
    var onMood: ((String) -> Unit)? = null

    /** Speaks a whole reply. */
    fun speak(text: String, mood: String = "calm", voiceOverride: String? = null) {
        val ch = speakStream(mood, voiceOverride)
        ch.trySend(text)
        ch.close()
    }

    /**
     * Starts a reply that arrives piece by piece (streamed from the AI): send
     * sentences as soon as they are ready, then close(). She starts talking on
     * the first sentence while the rest is still being written.
     */
    fun speakStream(mood: String = "calm", voiceOverride: String? = null): SendChannel<String> {
        stop()
        activeVoiceId = voiceOverride ?: customVoiceId
        val input = Channel<String>(Channel.UNLIMITED)
        val gen = ++generation
        job = scope.launch {
            var anySpoken = false
            var started = false
            val all = StringBuffer()
            val unspoken = StringBuffer()
            try {
                val cloud = useAzure || (activeVoiceId.isNotBlank() && !activeVoiceId.startsWith(LOCAL) && eleven.ready)
                val phoneOk = if (cloud) phone.isReady else phone.awaitReady()
                if (!cloud && !phoneOk) {
                    withContext(Dispatchers.Main) {
                        onVoiceError?.invoke("এই ফোনের নিজস্ব কণ্ঠ কাজ করছে না। Settings-এ Azure voice চালু করুন · This phone has no working voice — turn on the Azure voice in Settings")
                    }
                }
                val items = Channel<Item>(Channel.UNLIMITED)
                launch {
                    var i = 0
                    for (piece in input) {
                        if (piece.startsWith(com.marin.talkingai.ai.MarinBrain.MOOD_MARK)) {
                            items.send(Item("", false, null, piece.removePrefix(com.marin.talkingai.ai.MarinBrain.MOOD_MARK)))
                            continue
                        }
                        all.append(piece).append(' ')
                        for ((bangla, sentence) in splitByScript(cleanForSpeech(piece))) {
                            if (!cloud && bangla && !warnedMissingBangla && phoneOk && phone.languageMissing(true)) {
                                warnedMissingBangla = true
                                withContext(Dispatchers.Main) {
                                    onVoiceError?.invoke("ফোনে বাংলা কণ্ঠ নেই। সুন্দর বাংলার জন্য Settings-এ Azure voice চালু করুন · No Bangla voice on this phone — use the Azure voice")
                                }
                            }
                            val c = if (filePlaybackBroken && !cloud) null else makeClip(sentence, bangla, mood, File(cacheDir, "s$gen-${i++}.wav"))
                            items.send(Item(sentence, bangla, c))
                        }
                    }
                    items.close()
                }
                val noBangla = !cloud && phoneOk && phone.languageMissing(true)
                for (item in items) {
                    if (item.mood != null) {
                        withContext(Dispatchers.Main) { if (gen == generation) onMood?.invoke(item.mood) }
                        continue
                    }
                    // A phone engine without Bangla would "speak" silence: show the text instead.
                    if (item.bangla && noBangla && item.clip == null) {
                        unspoken.append(item.text).append(' ')
                        continue
                    }
                    if (!started) {
                        started = true
                        withContext(Dispatchers.Main) { if (gen == generation) onSpeakingChanged?.invoke(true) }
                    }
                    withContext(Dispatchers.Main) { if (gen == generation) onSentence?.invoke(item.text) }
                    val played = item.clip != null && tryPlay(item.clip)
                    val ok = played || (phoneOk && phone.speakDirect(item.text, item.bangla, mood))
                    if (ok) anySpoken = true else unspoken.append(item.text).append(' ')
                }
            } finally {
                clip = null
                track = null
                withContext(Dispatchers.Main + NonCancellable) {
                    if (gen == generation) {
                        if (!anySpoken && all.isNotBlank()) {
                            onUnspoken?.invoke(all.toString().trim())
                        } else if (unspoken.isNotBlank()) {
                            onUnspoken?.invoke(unspoken.toString().trim())
                        }
                        onSentence?.invoke("")
                        onSpeakingChanged?.invoke(false)
                    }
                }
            }
        }
        return input
    }

    private suspend fun makeClip(text: String, bangla: Boolean, mood: String, f: File): WavClip? {
        return try {
            val ok = synthOne(text, bangla, mood, f)
            val c = if (ok) WavClip.read(f, text)?.takeIf { !it.isSilent } else null
            // If the phone engine can't make audio files, speak directly from now on.
            if (c == null && !useAzure && !useCustom && currentCoroutineContext().isActive) filePlaybackBroken = true
            c
        } catch (e: Exception) {
            if (!useAzure && !useCustom && currentCoroutineContext().isActive) filePlaybackBroken = true
            null
        } finally {
            f.delete()
        }
    }

    private suspend fun synthOne(text: String, bangla: Boolean, mood: String, out: File): Boolean {
        val local = if (activeVoiceId.startsWith(LOCAL)) localProfiles[activeVoiceId] else null
        if (local != null) {
            try {
                if (synthMatched(text, bangla, mood, out, local)) return true
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("Voice Match error — using the normal voice") }
            }
        }
        if (activeVoiceId.isNotBlank() && !activeVoiceId.startsWith(LOCAL) && eleven.ready) {
            try {
                if (eleven.synth(activeVoiceId, text, bangla, mood, out)) return true
            } catch (e: VoiceException) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("${e.message} — using the normal voice") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("ElevenLabs unreachable — using the normal voice") }
            }
        }
        if (useAzure) {
            try {
                if (azure.synth(text, bangla, mood, out)) return true
            } catch (e: VoiceException) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("${e.message} — using phone voice") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("Azure voice unreachable — using phone voice") }
            }
        }
        return phone.synth(text, bangla, mood, out)
    }

    /** Normal voice (Azure or phone) with an exact pitch factor. */
    private suspend fun synthBase(text: String, bangla: Boolean, mood: String, out: File, pitch: Float): Boolean {
        if (useAzure) {
            try {
                if (azure.synth(text, bangla, mood, out, pitch)) return true
            } catch (_: Exception) {}
        }
        return phone.synth(text, bangla, mood, out, pitch)
    }

    private fun engineKey(bangla: Boolean) =
        if (useAzure) "azure:" + (if (bangla) azure.banglaVoice else azure.englishVoice) + ":" + azure.rate
        else "phone:" + (if (bangla) "bn:" + phone.banglaVoiceName else "en:" + phone.englishVoiceName) + ":" + phone.rate

    /** Measures how the built-in voice sounds, once per voice. */
    private suspend fun calibrate(bangla: Boolean): VoiceProfile? {
        val key = engineKey(bangla)
        calibration[key]?.let { return it }
        val f = File(cacheDir, "calib.wav")
        try {
            val text = if (bangla) CALIB_BN else CALIB_EN
            if (!synthBase(text, bangla, "calm", f, 1f)) return null
            val c = WavClip.read(f, text) ?: return null
            val floats = FloatArray(c.frames) { c.pcm[it * c.channels] / 32768f }
            val prof = withContext(Dispatchers.Default) { VoiceMatch.analyse(floats, c.sampleRate) } ?: return null
            calibration[key] = prof
            return prof
        } finally {
            f.delete()
        }
    }

    /** Speaks with the built-in voice reshaped to the user's own voice (free, on the phone). */
    private suspend fun synthMatched(text: String, bangla: Boolean, mood: String, out: File, user: VoiceProfile): Boolean {
        val tts = calibrate(bangla) ?: return false
        val alpha = VoiceMatch.bestAlpha(user, tts)
        val gains = VoiceMatch.eqGains(user, tts, alpha)
        // Ask the engine for the pitch that, after the formant shift, lands on the user's pitch.
        val pitch = (user.f0 / (tts.f0 * alpha)).toFloat().coerceIn(0.5f, 2.0f)
        val raw = File(out.parentFile, out.name + ".raw.wav")
        try {
            if (!synthBase(text, bangla, mood, raw, pitch)) return false
            val c = WavClip.read(raw, text) ?: return false
            val mono = if (c.channels == 1) c.pcm else ShortArray(c.frames) { c.pcm[it * c.channels] }
            val shaped = withContext(Dispatchers.Default) { VoiceMatch.process(mono, c.sampleRate, alpha, gains) }
            val bytes = java.nio.ByteBuffer.allocate(shaped.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            shaped.forEach { bytes.putShort(it) }
            ElevenLabs.writeWav(out, bytes.array(), c.sampleRate)
            return true
        } finally {
            raw.delete()
        }
    }

    /** Plays a clip with lip-sync. Returns false if this phone can't play it this way. */
    private suspend fun tryPlay(c: WavClip): Boolean = withContext(Dispatchers.IO) {
        val t = try {
            val channelMask = if (c.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minBuf = AudioTrack.getMinBufferSize(c.sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) throw IllegalStateException("bad audio format")
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(c.sampleRate)
                        .setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf * 4, 16384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { if (it.state != AudioTrack.STATE_INITIALIZED) { it.release(); throw IllegalStateException("audio not ready") } }
        } catch (e: Exception) {
            filePlaybackBroken = true
            return@withContext false
        }
        try {
            clip = c
            track = t
            t.play()
            var off = 0
            val chunk = 4096
            while (isActive && off < c.pcm.size) {
                val n = t.write(c.pcm, off, minOf(chunk, c.pcm.size - off))
                if (n <= 0) break
                off += n
            }
            var last = -1
            var still = 0
            while (isActive && t.playbackHeadPosition < c.frames - 64) {
                delay(15)
                val p = t.playbackHeadPosition
                still = if (p == last) still + 1 else 0
                last = p
                if (still > 80) break // stuck for over a second
            }
            if (isActive) delay(60)
            true
        } catch (e: Exception) {
            filePlaybackBroken = true
            false
        } finally {
            track = null
            clip = null
            try { t.stop() } catch (_: Exception) {}
            try { t.release() } catch (_: Exception) {}
        }
    }

    /** Stops talking immediately. Call from the main thread. */
    fun stop() {
        val wasActive = job?.isActive == true
        generation++
        job?.cancel()
        job = null
        track?.let { try { it.pause(); it.flush() } catch (_: Exception) {} }
        phone.stopAll()
        if (wasActive) {
            onSentence?.invoke("")
            onSpeakingChanged?.invoke(false)
        }
    }

    fun shutdown() {
        stop()
        phone.shutdown()
    }

    companion object {
        /** Ids of Voice Match voices start with this. */
        const val LOCAL = "local:"
        private const val CALIB_BN = "আজ আকাশটা খুব সুন্দর, চলো একটু গল্প করি আর মন খুলে হাসি। তুমি কেমন আছ?"
        private const val CALIB_EN = "Hello there! Today is a lovely day, and I would really love to chat with you for a while."

        /** Removes emoji, markdown and similar things a voice shouldn't read out. */
        fun cleanForSpeech(text: String): String = text
            .replace(Regex("[\\p{So}\\p{Cn}\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), " ")
            .replace(Regex("[*_#`~>|\\[\\]]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        private fun isBanglaChar(c: Char) = c in 'ঀ'..'৿'

        /** Splits text into sentences, each tagged as Bangla script or Latin script. */
        fun splitByScript(text: String): List<Pair<Boolean, String>> {
            if (text.isBlank()) return emptyList()
            val sentences = text.split(Regex("(?<=[.!?।])\\s+")).filter { it.isNotBlank() }
            val out = mutableListOf<Pair<Boolean, String>>()
            for (s in sentences) {
                val bn = s.count(::isBanglaChar)
                val latin = s.count { it in 'a'..'z' || it in 'A'..'Z' }
                val isBangla = bn > 0 && bn >= latin / 3
                val last = out.lastOrNull()
                // Merge short neighbours of the same language so playback has fewer gaps.
                if (last != null && last.first == isBangla && last.second.length + s.length < 160) {
                    out[out.lastIndex] = isBangla to (last.second + " " + s)
                } else {
                    out += isBangla to s
                }
            }
            return out
        }
    }
}
