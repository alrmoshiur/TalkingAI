package com.marin.talkingai.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Listens to the user inside the app (no pop-up dialog), with live partial text
 * and a loudness level for the listening animation. Use from the main thread.
 */
class MarinEars(private val context: Context) {
    var onLevel: ((Float) -> Unit)? = null
    var onPartial: ((String) -> Unit)? = null
    var onResult: ((String) -> Unit)? = null
    /** Called when listening ends without a result; the String is a short reason. */
    var onNothing: ((String) -> Unit)? = null
    /** You finished speaking; the words are being understood now. */
    var onRecorded: (() -> Unit)? = null

    private var recognizer: SpeechRecognizer? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    // Our own "you've finished talking" check (many phones wait far too long by themselves).
    private var lastPartial = ""
    private var lastPartialAt = 0L
    private var lastLoudAt = 0L
    private var quietDb = 100f
    private var finishing = false
    private var watch: Runnable? = null

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(language: String) {
        stop()
        val r = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            onNothing?.invoke("unavailable")
            return
        }
        recognizer = r
        lastPartial = ""
        lastPartialAt = 0L
        lastLoudAt = android.os.SystemClock.elapsedRealtime()
        quietDb = 100f
        finishing = false
        val w = object : Runnable {
            override fun run() {
                if (recognizer !== r) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (!finishing && lastPartial.isNotBlank() && now - lastLoudAt > 850 && now - lastPartialAt > 650) {
                    finishing = true
                    try { r.stopListening() } catch (_: Exception) {}
                    onRecorded?.invoke()
                    // Some phones never send the final result after that: use the last words heard.
                    handler.postDelayed({
                        if (recognizer === r) {
                            val text = lastPartial
                            release()
                            onResult?.invoke(text)
                        }
                    }, 2500)
                    return
                }
                handler.postDelayed(this, 120)
            }
        }
        watch = w
        handler.postDelayed(w, 400)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (recognizer !== r) return
                quietDb = if (rmsdB < quietDb) rmsdB else quietDb + (rmsdB - quietDb) * 0.002f
                if (rmsdB > quietDb + 4f) lastLoudAt = android.os.SystemClock.elapsedRealtime()
                onLevel?.invoke(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (recognizer === r && lastPartial.isNotBlank() && !finishing) {
                    finishing = true
                    onRecorded?.invoke()
                }
            }
            override fun onError(error: Int) {
                if (recognizer !== r) return // a late callback from an old session
                val reason = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "silence"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "unavailable"
                    else -> "error"
                }
                release()
                onNothing?.invoke(reason)
            }
            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                release()
                if (text.isBlank()) onNothing?.invoke("silence") else onResult?.invoke(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (recognizer !== r) return
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) {
                    if (text != lastPartial) {
                        lastPartial = text
                        lastPartialAt = android.os.SystemClock.elapsedRealtime()
                    }
                    onPartial?.invoke(text)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Give the user time to pause and think without being cut off.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 600L)
            if (Build.VERSION.SDK_INT >= 34) {
                // Newer phones can tell Bangla and English apart by themselves.
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, arrayListOf("bn-BD", "en-US"))
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, arrayListOf("bn-BD", "en-US"))
            }
        }
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            release()
            onNothing?.invoke("unavailable")
        }
    }

    /** Stop listening and use what was heard so far. */
    fun finish() {
        try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    fun stop() {
        watch?.let { handler.removeCallbacks(it) }
        val r = recognizer
        recognizer = null
        try {
            r?.cancel()
            r?.destroy()
        } catch (_: Exception) {}
    }

    private fun release() {
        watch?.let { handler.removeCallbacks(it) }
        val r = recognizer
        recognizer = null
        try { r?.destroy() } catch (_: Exception) {}
    }
}
