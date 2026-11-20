package com.marin.talkingai.voice

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

open class VoiceException(message: String) : Exception(message)

/** The cloud voice's free quota ran out for now (HTTP 429). */
class QuotaException(message: String) : VoiceException(message)

/** Turns a sentence into a WAV file. */
interface Synth {
    /**
     * [pitchOverride]: exact pitch factor instead of the user's pitch setting (Voice Match).
     * [voiceOverride]: a specific voice name instead of the character's. [rateMul]: extra speed factor.
     */
    suspend fun synth(
        text: String,
        bangla: Boolean,
        mood: String,
        out: File,
        pitchOverride: Float? = null,
        voiceOverride: String? = null,
        rateMul: Float = 1f,
    ): Boolean
}

/** The phone's own text-to-speech engine (free, works offline with Google TTS). */
class PhoneSynth(context: Context) : Synth {
    var pitch = 1.12f
    var rate = 1.0f
    var banglaVoiceName = ""
    var englishVoiceName = ""

    private val ready = CompletableDeferred<Boolean>()
    @Volatile private var readyFlag = false
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val counter = AtomicInteger(0)

    /** For the fallback lip-sync when audio is played by the engine itself. */
    @Volatile var directSpeaking = false
        private set
    @Volatile var lastWordAt = 0L
        private set
    @Volatile var gotWordEvents = false
        private set
    @Volatile private var directId: String? = null

    /** Google's engine has the best Bangla voices, so prefer it when it's installed. */
    val engineName: String? = GOOGLE_TTS.takeIf { isInstalled(context, it) }

    private val tts: TextToSpeech = if (engineName != null) {
        TextToSpeech(context.applicationContext, { status -> onInit(status) }, engineName)
    } else {
        TextToSpeech(context.applicationContext) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        val ok = status == TextToSpeech.SUCCESS
        if (ok) {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId == directId) directSpeaking = true
                }

                override fun onDone(utteranceId: String?) = finish(utteranceId, true)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = finish(utteranceId, false)

                override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId, false)

                override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId, false)

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (utteranceId == directId) {
                        gotWordEvents = true
                        lastWordAt = SystemClock.elapsedRealtime()
                    }
                }
            })
        }
        readyFlag = ok
        ready.complete(ok)
    }

    private fun finish(id: String?, ok: Boolean) {
        if (id != null && id == directId) {
            directSpeaking = false
            directId = null
        }
        pending.remove(id)?.complete(ok)
    }

    val isReady: Boolean get() = readyFlag

    /** Waits (up to a few seconds) for the engine to start. */
    suspend fun awaitReady(): Boolean = withTimeoutOrNull(8_000) { ready.await() } ?: false

    private fun prepare(bangla: Boolean, mood: String, pitchOverride: Float? = null, voiceOverride: String? = null, rateMul: Float = 1f) {
        val voice = voiceOverride?.let { name -> voicesFor(bangla).firstOrNull { it.name == name } } ?: pickVoice(bangla)
        try {
            if (voice != null) tts.voice = voice else tts.language = if (bangla) BANGLA else ENGLISH
        } catch (e: Exception) {
            tts.language = if (bangla) BANGLA else ENGLISH
        }
        tts.setPitch(if (pitchOverride != null) pitchOverride * (1f + moodPitch(mood)) else pitch + moodPitch(mood))
        tts.setSpeechRate(rate * rateMul)
    }

    override suspend fun synth(
        text: String,
        bangla: Boolean,
        mood: String,
        out: File,
        pitchOverride: Float?,
        voiceOverride: String?,
        rateMul: Float,
    ): Boolean {
        if (!awaitReady()) return false
        val id = "file-${counter.incrementAndGet()}"
        val done = CompletableDeferred<Boolean>()
        pending[id] = done
        val queued = withContext(Dispatchers.Main) {
            prepare(bangla, mood, pitchOverride, voiceOverride, rateMul)
            tts.synthesizeToFile(text, Bundle(), out, id) == TextToSpeech.SUCCESS
        }
        if (!queued) {
            pending.remove(id)
            return false
        }
        val ok = withTimeoutOrNull(12_000L + text.length * 60L) { done.await() } ?: false
        pending.remove(id)
        return ok && out.length() > 100
    }

    /** Plays the sentence straight through the engine (used when file playback isn't possible). */
    suspend fun speakDirect(text: String, bangla: Boolean, mood: String): Boolean {
        if (!awaitReady()) return false
        val id = "say-${counter.incrementAndGet()}"
        val done = CompletableDeferred<Boolean>()
        pending[id] = done
        gotWordEvents = false
        directId = id
        val queued = withContext(Dispatchers.Main) {
            prepare(bangla, mood)
            tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id) == TextToSpeech.SUCCESS
        }
        if (!queued) {
            pending.remove(id)
            directId = null
            return false
        }
        val ok = withTimeoutOrNull(30_000L + text.length * 150L) { done.await() } ?: false
        pending.remove(id)
        directSpeaking = false
        return ok
    }

    fun stopAll() {
        directSpeaking = false
        directId = null
        if (readyFlag) try { tts.stop() } catch (_: Exception) {}
        pending.values.forEach { it.complete(false) }
        pending.clear()
    }

    /** Package of the speech engine in use (e.g. com.google.android.tts), or "" if none. */
    fun engineInUse(): String = try {
        if (readyFlag) tts.defaultEngine.orEmpty().let { engineName ?: it } else ""
    } catch (e: Exception) {
        ""
    }

    /** True when the phone has no voice data for this language. */
    fun languageMissing(bangla: Boolean): Boolean = try {
        readyFlag && tts.isLanguageAvailable(if (bangla) BANGLA else ENGLISH) < TextToSpeech.LANG_AVAILABLE
    } catch (e: Exception) {
        false
    }

    /** Voices available on this phone for a language, best first. */
    fun voicesFor(bangla: Boolean): List<Voice> {
        if (!isReady) return emptyList()
        val lang = if (bangla) "bn" else "en"
        return try {
            (tts.voices ?: emptySet())
                .filter { it.locale.language == lang && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                .sortedWith(compareByDescending<Voice> { femaleScore(it) }.thenByDescending { it.quality }.thenBy { it.name })
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun pickVoice(bangla: Boolean): Voice? {
        val list = voicesFor(bangla)
        if (list.isEmpty()) return null
        val preferred = if (bangla) banglaVoiceName else englishVoiceName
        if (preferred.isNotBlank()) list.firstOrNull { it.name == preferred }?.let { return it }
        val country = if (bangla) "BD" else "US"
        return list.firstOrNull { it.locale.country.equals(country, true) && femaleScore(it) > 0 }
            ?: list.firstOrNull { femaleScore(it) > 0 }
            ?: list.firstOrNull { it.locale.country.equals(country, true) }
            ?: list.first()
    }

    /** Android doesn't expose voice gender, so use known Google TTS female voice ids. */
    private fun femaleScore(v: Voice): Int {
        val n = v.name.lowercase()
        if (n.contains("male") && !n.contains("female")) return -1
        if (n.contains("female")) return 3
        return if (FEMALE_HINTS.any { n.contains(it) }) 2 else 0
    }

    fun shutdown() {
        stopAll()
        try { tts.shutdown() } catch (_: Exception) {}
    }

    companion object {
        const val GOOGLE_TTS = "com.google.android.tts"
        val BANGLA: Locale = Locale("bn", "BD")
        val ENGLISH: Locale = Locale.US
        private val FEMALE_HINTS = listOf(
            "en-us-x-sfg", "en-us-x-tpc", "en-us-x-iog", "en-us-x-tpf",
            "en-gb-x-gba", "en-gb-x-gbc", "en-gb-x-gbg", "en-in-x-ahp", "en-in-x-cxx",
            "en-au-x-aua", "en-au-x-auc",
            "bn-bd-x-ban", "bn-in-x-bnf", "bn-in-x-bnx", "bn-in-x-bin",
        )

        fun moodPitch(mood: String) = when (mood) {
            "excited", "happy", "laughing", "playful", "surprised" -> 0.04f
            "sad" -> -0.06f
            "shy", "love" -> 0.02f
            else -> 0f
        }

        fun isInstalled(context: Context, pkg: String): Boolean = try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * Microsoft Azure neural voices — much more natural, especially for Bangla
 * (bn-BD-NabanitaNeural). Azure's free tier includes 500,000 characters a month.
 */
class AzureSynth : Synth {
    var key = ""
    var region = "southeastasia"
    var banglaVoice = "bn-BD-NabanitaNeural"
    var englishVoice = "en-US-AvaNeural"
    var pitch = 1.12f
    var rate = 1.0f

    override suspend fun synth(
        text: String,
        bangla: Boolean,
        mood: String,
        out: File,
        pitchOverride: Float?,
        voiceOverride: String?,
        rateMul: Float,
    ): Boolean = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw VoiceException("Azure key missing")
        val voice = voiceOverride ?: if (bangla) banglaVoice else englishVoice
        val lang = voice.substring(0, 5)
        val pitchPct = if (pitchOverride != null) {
            ((pitchOverride - 1f) * 100f + PhoneSynth.moodPitch(mood) * 100f).toInt().coerceIn(-50, 100)
        } else {
            ((pitch - 1f) * 50f + PhoneSynth.moodPitch(mood) * 100f).toInt()
        }
        val ratePct = ((rate * rateMul - 1f) * 100f).toInt().coerceIn(-40, 60)
        val style = azureStyle(mood)
        val inner = "<prosody pitch=\"${signed(pitchPct)}%\" rate=\"${signed(ratePct)}%\">${escape(text)}</prosody>"
        val body = if (!bangla && style != null) {
            "<mstts:express-as style=\"$style\">$inner</mstts:express-as>"
        } else inner
        val ssml = "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" " +
            "xmlns:mstts=\"https://www.w3.org/2001/mstts\" xml:lang=\"$lang\">" +
            "<voice name=\"$voice\">$body</voice></speak>"

        val conn = URL("https://$region.tts.speech.microsoft.com/cognitiveservices/v1").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Ocp-Apim-Subscription-Key", key)
            conn.setRequestProperty("Content-Type", "application/ssml+xml")
            conn.setRequestProperty("X-Microsoft-OutputFormat", "riff-24khz-16bit-mono-pcm")
            conn.setRequestProperty("User-Agent", "MarinAI")
            conn.outputStream.use { it.write(ssml.toByteArray(Charsets.UTF_8)) }
            when (val code = conn.responseCode) {
                200 -> {
                    conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
                    true
                }
                401, 403 -> throw VoiceException("Azure key or region is wrong ($code)")
                429 -> throw VoiceException("Azure free limit reached for now (429)")
                else -> throw VoiceException("Azure voice error $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun signed(v: Int) = if (v >= 0) "+$v" else "$v"

    private fun azureStyle(mood: String) = when (mood) {
        "happy", "laughing", "excited", "playful" -> "cheerful"
        "sad" -> "sad"
        "love", "shy" -> "friendly"
        else -> null
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
