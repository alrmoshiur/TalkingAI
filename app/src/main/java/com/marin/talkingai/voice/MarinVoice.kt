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

    private class Item(val text: String, val bangla: Boolean, val clip: WavClip?)

    fun speak(text: String, mood: String = "calm") {
        stop()
        val parts = splitByScript(cleanForSpeech(text))
        if (parts.isEmpty()) return
        val gen = ++generation
        job = scope.launch {
            withContext(Dispatchers.Main) { if (gen == generation) onSpeakingChanged?.invoke(true) }
            var anySpoken = false
            try {
                if (!useAzure && !phone.awaitReady()) {
                    withContext(Dispatchers.Main) {
                        onVoiceError?.invoke("ফোনে Text-to-Speech চালু নেই। Play Store থেকে 'Google Speech Services' ইনস্টল করুন · No text-to-speech engine on this phone")
                    }
                } else {
                    if (!useAzure && !warnedMissingBangla && parts.any { it.first } && phone.languageMissing(true)) {
                        warnedMissingBangla = true
                        withContext(Dispatchers.Main) {
                            onVoiceError?.invoke("বাংলা কণ্ঠ ইনস্টল নেই। Settings → 'Download more phone voices' থেকে বাংলা ডাউনলোড করুন")
                        }
                    }
                    val items = Channel<Item>(Channel.UNLIMITED)
                    // Prepare the next sentences while earlier ones play.
                    launch {
                        parts.forEachIndexed { i, (bangla, sentence) ->
                            val c = if (filePlaybackBroken && !useAzure) null else makeClip(sentence, bangla, mood, File(cacheDir, "s$gen-$i.wav"))
                            items.send(Item(sentence, bangla, c))
                        }
                        items.close()
                    }
                    for (item in items) {
                        withContext(Dispatchers.Main) { onSentence?.invoke(item.text) }
                        val played = item.clip != null && tryPlay(item.clip)
                        val ok = played || phone.speakDirect(item.text, item.bangla, mood)
                        if (ok) anySpoken = true
                    }
                }
            } finally {
                clip = null
                track = null
                withContext(Dispatchers.Main + NonCancellable) {
                    if (gen == generation) {
                        if (!anySpoken) onUnspoken?.invoke(text)
                        onSentence?.invoke("")
                        onSpeakingChanged?.invoke(false)
                    }
                }
            }
        }
    }

    private suspend fun makeClip(text: String, bangla: Boolean, mood: String, f: File): WavClip? {
        return try {
            val ok = synthOne(text, bangla, mood, f)
            val c = if (ok) WavClip.read(f, text) else null
            // If the phone engine can't make audio files, speak directly from now on.
            if (c == null && !useAzure && currentCoroutineContext().isActive) filePlaybackBroken = true
            c
        } catch (e: Exception) {
            if (!useAzure && currentCoroutineContext().isActive) filePlaybackBroken = true
            null
        } finally {
            f.delete()
        }
    }

    private suspend fun synthOne(text: String, bangla: Boolean, mood: String, out: File): Boolean {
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
