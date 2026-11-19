package com.marin.talkingai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Marin's voice: synthesises each sentence (phone TTS or Azure neural voice),
 * plays it, and exposes the live mouth shape so the face can lip-sync to it.
 * Bangla and English sentences use their own voices.
 */
class MarinVoice(context: Context) {
    val phone = PhoneSynth(context)
    val azure = AzureSynth()
    var useAzure = false

    /** Called on the main thread. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null
    var onSentence: ((String) -> Unit)? = null
    var onVoiceError: ((String) -> Unit)? = null

    private val cacheDir = File(context.cacheDir, "voice").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    @Volatile private var track: AudioTrack? = null
    @Volatile private var clip: WavClip? = null
    @Volatile private var generation = 0

    /** Current mouth opening (0..1) and width (0 = round, 1 = wide). Safe to call every frame. */
    fun mouth(): Pair<Float, Float> {
        val t = track ?: return 0f to 0f
        val c = clip ?: return 0f to 0f
        val head = try { t.playbackHeadPosition } catch (e: Exception) { return 0f to 0f }
        // A little look-ahead looks more natural (the eye expects lips slightly before sound).
        return c.mouthAt(head + c.sampleRate / 25)
    }

    val isSpeaking: Boolean get() = job?.isActive == true

    fun speak(text: String, mood: String = "calm") {
        stop()
        val parts = splitByScript(cleanForSpeech(text))
        if (parts.isEmpty()) return
        val gen = ++generation
        job = scope.launch {
            withContext(Dispatchers.Main) { if (gen == generation) onSpeakingChanged?.invoke(true) }
            try {
                val clips = Channel<WavClip>(Channel.UNLIMITED)
                // Synthesise ahead while earlier sentences play.
                launch {
                    parts.forEachIndexed { i, (bangla, sentence) ->
                        val f = File(cacheDir, "s$i.wav")
                        val ok = synthOne(sentence, bangla, mood, f)
                        if (ok) WavClip.read(f, sentence)?.let { clips.send(it) }
                        f.delete()
                    }
                    clips.close()
                }
                for (c in clips) {
                    withContext(Dispatchers.Main) { onSentence?.invoke(c.text) }
                    play(c)
                }
            } finally {
                clip = null
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    if (gen == generation) {
                        onSentence?.invoke("")
                        onSpeakingChanged?.invoke(false)
                    }
                }
            }
        }
    }

    private suspend fun synthOne(text: String, bangla: Boolean, mood: String, out: File): Boolean {
        if (useAzure) {
            try {
                if (azure.synth(text, bangla, mood, out)) return true
            } catch (e: VoiceException) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke(e.message ?: "Azure error") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("Azure voice unreachable — using phone voice") }
            }
        }
        return phone.synth(text, bangla, mood, out)
    }

    private suspend fun play(c: WavClip) = withContext(Dispatchers.IO) {
        val channelMask = if (c.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(c.sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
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
            while (isActive && t.playbackHeadPosition < c.frames - 64) delay(15)
            if (isActive) delay(60)
        } finally {
            track = null
            try { t.stop() } catch (_: Exception) {}
            t.release()
        }
    }

    /** Stops talking immediately. Call from the main thread. */
    fun stop() {
        val wasActive = job?.isActive == true
        generation++
        job?.cancel()
        job = null
        track?.let { try { it.pause(); it.flush() } catch (_: Exception) {} }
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
            .replace(Regex("[*_#`~>|]"), " ")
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
