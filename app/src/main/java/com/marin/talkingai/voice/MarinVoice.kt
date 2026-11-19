package com.marin.talkingai.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/**
 * Marin's voice. Uses the phone's text-to-speech engine (Google TTS works best)
 * and switches between a Bangla and an English female voice sentence by sentence,
 * so mixed Bangla/English replies sound natural.
 */
class MarinVoice(context: Context) {

    var ready = false
        private set

    var pitch = 1.15f
    var rate = 0.95f
    var banglaVoiceName = ""
    var englishVoiceName = ""

    /** Called on a background thread when speaking starts / fully finishes. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    private var lastUtteranceId: String? = null
    private var counter = 0

    /** Called on the main thread once the voice engine is ready (or failed). */
    var onReady: ((Boolean) -> Unit)? = null

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status -> onInit(status) }

    private fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        onReady?.invoke(ready)
        if (ready) {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    onSpeakingChanged?.invoke(true)
                }

                override fun onDone(utteranceId: String?) {
                    if (utteranceId == lastUtteranceId) onSpeakingChanged?.invoke(false)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == lastUtteranceId) onSpeakingChanged?.invoke(false)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == lastUtteranceId) onSpeakingChanged?.invoke(false)
                }
            })
        }
    }

    fun speak(text: String) {
        if (!ready) return
        val segments = splitByScript(cleanForSpeech(text))
        if (segments.isEmpty()) return
        segments.forEachIndexed { i, (isBangla, part) ->
            val voice = if (isBangla) pickVoice(BANGLA, banglaVoiceName) else pickVoice(ENGLISH, englishVoiceName)
            if (voice != null) tts.voice = voice else tts.language = if (isBangla) BANGLA else ENGLISH
            tts.setPitch(pitch)
            tts.setSpeechRate(rate)
            val id = "marin-${counter++}"
            if (i == segments.lastIndex) lastUtteranceId = id
            tts.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), id)
        }
    }

    fun stop() {
        lastUtteranceId = null
        if (ready) tts.stop()
        onSpeakingChanged?.invoke(false)
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    /** Voices available on this phone for a language, best quality first. */
    fun voicesFor(bangla: Boolean): List<Voice> {
        if (!ready) return emptyList()
        val lang = if (bangla) "bn" else "en"
        return try {
            (tts.voices ?: emptySet())
                .filter { it.locale.language == lang && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                .sortedWith(compareByDescending<Voice> { femaleScore(it) }.thenByDescending { it.quality }.thenBy { it.name })
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun hasBanglaVoice(): Boolean = voicesFor(true).isNotEmpty() ||
        (ready && tts.isLanguageAvailable(BANGLA) >= TextToSpeech.LANG_AVAILABLE)

    private fun pickVoice(locale: Locale, preferred: String): Voice? {
        val list = voicesFor(locale.language == "bn")
        if (list.isEmpty()) return null
        if (preferred.isNotBlank()) list.firstOrNull { it.name == preferred }?.let { return it }
        // Prefer the user's region (Bangladesh for Bangla, US for English), then female-sounding voices.
        return list.firstOrNull { it.locale.country.equals(locale.country, true) && femaleScore(it) > 0 }
            ?: list.firstOrNull { femaleScore(it) > 0 }
            ?: list.firstOrNull { it.locale.country.equals(locale.country, true) }
            ?: list.first()
    }

    /** Android doesn't expose voice gender, so use known Google TTS female voice ids. */
    private fun femaleScore(v: Voice): Int {
        val n = v.name.lowercase()
        if (n.contains("male") && !n.contains("female")) return -1
        if (n.contains("female")) return 3
        return if (FEMALE_HINTS.any { n.contains(it) }) 2 else 0
    }

    companion object {
        val BANGLA: Locale = Locale("bn", "BD")
        val ENGLISH: Locale = Locale.US

        private val FEMALE_HINTS = listOf(
            "en-us-x-sfg", "en-us-x-tpc", "en-us-x-iog", "en-us-x-tpf",
            "en-gb-x-gba", "en-gb-x-gbc", "en-gb-x-gbg", "en-in-x-ahp", "en-in-x-cxx",
            "en-au-x-aua", "en-au-x-auc",
            "bn-bd-x-ban", "bn-in-x-bnf", "bn-in-x-bnx", "bn-in-x-bin",
        )

        /** Removes emoji, markdown and similar things a voice shouldn't read out. */
        fun cleanForSpeech(text: String): String = text
            .replace(Regex("[\\p{So}\\p{Cn}\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), " ")
            .replace(Regex("[*_#`~>|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        private fun isBanglaChar(c: Char) = c in 'ঀ'..'৿'

        /** Splits text into runs of Bangla-script and Latin-script sentences. */
        fun splitByScript(text: String): List<Pair<Boolean, String>> {
            if (text.isBlank()) return emptyList()
            val sentences = text.split(Regex("(?<=[.!?।])\\s+")).filter { it.isNotBlank() }
            val out = mutableListOf<Pair<Boolean, String>>()
            for (s in sentences) {
                val bn = s.count(::isBanglaChar)
                val latin = s.count { it in 'a'..'z' || it in 'A'..'Z' }
                val isBangla = bn > 0 && bn >= latin / 3
                val last = out.lastOrNull()
                if (last != null && last.first == isBangla) out[out.lastIndex] = isBangla to (last.second + " " + s)
                else out += isBangla to s
            }
            return out
        }
    }
}
