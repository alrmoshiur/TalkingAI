package com.marin.talkingai.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marin.talkingai.ai.MarinBrain
import com.marin.talkingai.ai.MarinException
import com.marin.talkingai.data.ChatMessage
import com.marin.talkingai.data.ChatStore
import com.marin.talkingai.data.Memory
import com.marin.talkingai.data.Prefs
import com.marin.talkingai.data.ReplyLanguage
import com.marin.talkingai.data.VoiceEngine
import com.marin.talkingai.voice.MarinEars
import com.marin.talkingai.voice.MarinVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

enum class Screen { HOME, SETTINGS, MEMORIES }

/** What Marin is doing right now; drives her animation and the controls. */
enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

class MarinViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val store = ChatStore(app)
    private val brain = MarinBrain()
    val voice = MarinVoice(app)
    val ears = MarinEars(app)

    val messages = mutableStateListOf<ChatMessage>()
    val memories = mutableStateListOf<Memory>()

    var screen by mutableStateOf(Screen.HOME)
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var mood by mutableStateOf("happy")
        private set
    /** Live microphone loudness 0..1 while listening. */
    var micLevel by mutableStateOf(0f)
        private set
    var heardText by mutableStateOf("")
        private set
    var subtitle by mutableStateOf("")
        private set
    /** Short message shown above the controls (errors, hints). */
    var notice by mutableStateOf("")
        private set
    var lastReply by mutableStateOf("")
        private set

    private var noticeJob: Job? = null
    private var stoppedByUser = false
    private var greeted = false

    // Settings mirrored as Compose state so the screens update live.
    var apiKey by mutableStateOf(prefs.apiKey)
    var userName by mutableStateOf(prefs.userName)
    var replyLanguage by mutableStateOf(prefs.replyLanguage)
    var micLanguage by mutableStateOf(prefs.micLanguage)
    var autoListen by mutableStateOf(prefs.autoListen)
    var showSubtitles by mutableStateOf(prefs.showSubtitles)
    var pitch by mutableStateOf(prefs.pitch)
    var speechRate by mutableStateOf(prefs.speechRate)
    var voiceEngine by mutableStateOf(prefs.voiceEngine)
    var banglaVoice by mutableStateOf(prefs.banglaVoice)
    var englishVoice by mutableStateOf(prefs.englishVoice)
    var azureKey by mutableStateOf(prefs.azureKey)
    var azureRegion by mutableStateOf(prefs.azureRegion)
    var azureBanglaVoice by mutableStateOf(prefs.azureBanglaVoice)
    var azureEnglishVoice by mutableStateOf(prefs.azureEnglishVoice)
    var model by mutableStateOf(prefs.model)

    val daysTogether: Long
        get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - prefs.firstMetAt) + 1

    init {
        messages.addAll(store.loadMessages())
        memories.addAll(store.loadMemories())
        applyVoiceSettings()

        voice.onSpeakingChanged = { speaking ->
            if (speaking) {
                phase = Phase.SPEAKING
            } else if (phase == Phase.SPEAKING || phase == Phase.THINKING) {
                phase = Phase.IDLE
                if (autoListen && screen == Screen.HOME && !stoppedByUser) startListening()
            }
            if (!speaking) stoppedByUser = false
        }
        voice.onSentence = { subtitle = it }
        voice.onVoiceError = { showNotice(it) }

        ears.onLevel = { micLevel = it }
        ears.onPartial = { heardText = it }
        ears.onResult = { text ->
            micLevel = 0f
            heardText = text
            send(text)
        }
        ears.onNothing = { reason ->
            micLevel = 0f
            if (phase == Phase.LISTENING) phase = Phase.IDLE
            heardText = ""
            when (reason) {
                "network" -> showNotice("ইন্টারনেট দুর্বল, আবার চেষ্টা করুন · Network problem")
                "permission" -> showNotice("মাইক্রোফোনের অনুমতি দিন · Please allow the microphone")
                "language" -> showNotice("এই ভাষায় শোনা যাচ্ছে না, Google app আপডেট করুন · Language not supported")
                "error" -> showNotice("শুনতে সমস্যা হয়েছে, আবার চাপুন · Couldn't hear, tap again")
            }
        }
    }

    /** Say hello once when the app opens. */
    fun greetOnce() {
        if (greeted) return
        greeted = true
        viewModelScope.launch {
            delay(1200)
            if (phase != Phase.IDLE) return@launch
            val greeting = when {
                messages.isEmpty() -> "হাই! আমি মারিন। তোমার সাথে পরিচিত হয়ে খুব ভালো লাগছে! তোমার নাম কী?"
                prefs.userName.isNotBlank() -> "${prefs.userName}! তুমি এসেছ! আজ কেমন আছ?"
                else -> "আবার দেখা হলো! আজ কেমন আছ?"
            }
            if (messages.isEmpty()) {
                messages += ChatMessage(fromUser = false, text = greeting)
                store.saveMessages(messages)
            }
            mood = "happy"
            lastReply = greeting
            if (prefs.apiKey.isBlank()) stoppedByUser = true // don't open the mic before setup
            voice.speak(greeting, mood)
        }
    }

    // ---------- talking ----------

    /** The big button: listen, finish listening, or interrupt Marin and listen. */
    fun onTalkButton() {
        when (phase) {
            Phase.IDLE -> startListening()
            Phase.LISTENING -> ears.finish()
            Phase.SPEAKING -> startListening()
            Phase.THINKING -> {}
        }
    }

    fun startListening() {
        if (phase == Phase.THINKING) return
        if (voice.isSpeaking) {
            stoppedByUser = true
            voice.stop()
        }
        heardText = ""
        micLevel = 0f
        phase = Phase.LISTENING
        ears.start(micLanguage)
    }

    fun cancelListening() {
        ears.stop()
        micLevel = 0f
        if (phase == Phase.LISTENING) phase = Phase.IDLE
    }

    fun stopSpeaking() {
        stoppedByUser = true
        voice.stop()
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || phase == Phase.THINKING) return
        if (voice.isSpeaking) {
            stoppedByUser = true
            voice.stop()
        }
        ears.stop()
        messages += ChatMessage(fromUser = true, text = clean)
        store.saveMessages(messages)
        phase = Phase.THINKING
        mood = "thinking"
        viewModelScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) {
                    brain.reply(
                        apiKey = prefs.apiKey,
                        model = prefs.model,
                        history = messages.toList(),
                        memories = memories.toList(),
                        userName = prefs.userName,
                        language = prefs.replyLanguage,
                        firstMetAt = prefs.firstMetAt,
                    )
                }
                messages += ChatMessage(fromUser = false, text = reply.text)
                store.saveMessages(messages)
                addMemories(reply.newMemories, taughtByUser = false)
                mood = reply.mood
                lastReply = reply.text
                heardText = ""
                // Stay in "thinking" until her voice actually starts.
                if (MarinVoice.cleanForSpeech(reply.text).isBlank()) phase = Phase.IDLE
                voice.speak(reply.text, reply.mood)
            } catch (e: MarinException) {
                fail(e.message ?: "Error")
            } catch (e: Exception) {
                fail("কিছু একটা সমস্যা হয়েছে · Something went wrong: ${e.message}")
            }
        }
    }

    private fun fail(message: String) {
        // Drop the unanswered message so it isn't sent twice next time.
        if (messages.lastOrNull()?.fromUser == true) messages.removeAt(messages.lastIndex)
        store.saveMessages(messages)
        mood = "sad"
        phase = Phase.IDLE
        heardText = ""
        showNotice(message, 9000)
    }

    fun showNotice(text: String, ms: Long = 4500) {
        notice = text
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(ms)
            notice = ""
        }
    }

    fun repeatLast() {
        if (lastReply.isNotBlank() && phase == Phase.IDLE) {
            stoppedByUser = true
            voice.speak(lastReply, mood)
        }
    }

    // ---------- memories ----------

    fun teach(text: String) = addMemories(listOf(text), taughtByUser = true)

    private fun addMemories(items: List<String>, taughtByUser: Boolean) {
        var changed = false
        for (raw in items) {
            val t = raw.trim()
            if (t.isEmpty() || memories.any { it.text.equals(t, ignoreCase = true) }) continue
            memories += Memory(text = t, taughtByUser = taughtByUser)
            changed = true
        }
        if (changed) store.saveMemories(memories)
    }

    fun forget(m: Memory) {
        memories.remove(m)
        store.saveMemories(memories)
    }

    fun clearConversation() {
        stopSpeaking()
        messages.clear()
        store.saveMessages(messages)
    }

    // ---------- settings ----------

    /** null = not tested, "" = testing, "ok" = works, anything else = the problem. */
    var keyTest by mutableStateOf<String?>(null)
        private set

    fun testApiKey() {
        apiKey = Prefs.cleanKey(apiKey)
        keyTest = ""
        val key = apiKey
        val m = model
        viewModelScope.launch {
            val problem = withContext(Dispatchers.IO) { brain.testKey(key, m) }
            keyTest = problem ?: "ok"
            if (problem == null) saveSettings()
        }
    }

    fun saveSettings() {
        apiKey = Prefs.cleanKey(apiKey)
        prefs.apiKey = apiKey
        prefs.userName = userName
        prefs.replyLanguage = replyLanguage
        prefs.micLanguage = micLanguage
        prefs.autoListen = autoListen
        prefs.showSubtitles = showSubtitles
        prefs.pitch = pitch
        prefs.speechRate = speechRate
        prefs.voiceEngine = voiceEngine
        prefs.banglaVoice = banglaVoice
        prefs.englishVoice = englishVoice
        prefs.azureKey = azureKey
        prefs.azureRegion = azureRegion
        prefs.azureBanglaVoice = azureBanglaVoice
        prefs.azureEnglishVoice = azureEnglishVoice
        prefs.model = model
        applyVoiceSettings()
    }

    fun toggleMicLanguage() {
        micLanguage = if (micLanguage.startsWith("bn")) "en-US" else "bn-BD"
        prefs.micLanguage = micLanguage
    }

    fun toggleSubtitles() {
        showSubtitles = !showSubtitles
        prefs.showSubtitles = showSubtitles
    }

    fun testVoice(bangla: Boolean) {
        applyVoiceSettings(fromState = true)
        stoppedByUser = true
        voice.speak(
            if (bangla) "হাই! আমি মারিন। তোমার সাথে কথা বলতে আমার খুব ভালো লাগে!"
            else "Hi! I'm Marin. I really love talking with you!",
            "happy",
        )
    }

    private fun applyVoiceSettings(fromState: Boolean = false) {
        val p = if (fromState) pitch else prefs.pitch
        val r = if (fromState) speechRate else prefs.speechRate
        voice.phone.pitch = p
        voice.phone.rate = r
        voice.phone.banglaVoiceName = if (fromState) banglaVoice else prefs.banglaVoice
        voice.phone.englishVoiceName = if (fromState) englishVoice else prefs.englishVoice
        voice.azure.pitch = p
        voice.azure.rate = r
        voice.azure.key = (if (fromState) azureKey else prefs.azureKey).trim()
        voice.azure.region = (if (fromState) azureRegion else prefs.azureRegion).trim().lowercase()
        voice.azure.banglaVoice = if (fromState) azureBanglaVoice else prefs.azureBanglaVoice
        voice.azure.englishVoice = if (fromState) azureEnglishVoice else prefs.azureEnglishVoice
        voice.useAzure = (if (fromState) voiceEngine else prefs.voiceEngine) == VoiceEngine.AZURE &&
            voice.azure.key.isNotBlank()
    }

    override fun onCleared() {
        ears.stop()
        voice.shutdown()
        super.onCleared()
    }
}
