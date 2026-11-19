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
import com.marin.talkingai.voice.MarinVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

enum class Screen { CHAT, SETTINGS, MEMORIES }

class MarinViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val store = ChatStore(app)
    private val brain = MarinBrain()
    val voice = MarinVoice(app)

    val messages = mutableStateListOf<ChatMessage>()
    val memories = mutableStateListOf<Memory>()

    var screen by mutableStateOf(Screen.CHAT)
    var thinking by mutableStateOf(false)
        private set
    var speaking by mutableStateOf(false)
        private set
    var voiceReady by mutableStateOf(false)
        private set

    private var manualStop = false

    /** Set when the mic should open again automatically (hands-free mode). */
    var listenRequest by mutableStateOf(0)
        private set
    var listenHandled = 0

    // Settings mirrored as Compose state so the screens update live.
    var apiKey by mutableStateOf(prefs.apiKey)
    var userName by mutableStateOf(prefs.userName)
    var replyLanguage by mutableStateOf(prefs.replyLanguage)
    var micLanguage by mutableStateOf(prefs.micLanguage)
    var voiceEnabled by mutableStateOf(prefs.voiceEnabled)
    var autoListen by mutableStateOf(prefs.autoListen)
    var pitch by mutableStateOf(prefs.pitch)
    var speechRate by mutableStateOf(prefs.speechRate)
    var banglaVoice by mutableStateOf(prefs.banglaVoice)
    var englishVoice by mutableStateOf(prefs.englishVoice)
    var model by mutableStateOf(prefs.model)

    val daysTogether: Long
        get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - prefs.firstMetAt) + 1

    init {
        messages.addAll(store.loadMessages())
        memories.addAll(store.loadMemories())
        if (messages.isEmpty()) {
            messages += ChatMessage(
                fromUser = false,
                text = "হাই! আমি মারিন ✨ তোমার সাথে পরিচিত হয়ে খুব ভালো লাগছে! তোমার নাম কী?\nHi, I'm Marin! So happy to meet you — what's your name?",
            )
        }
        applyVoiceSettings()
        voice.onReady = { ok -> voiceReady = ok }
        voice.onSpeakingChanged = { isSpeaking ->
            viewModelScope.launch(Dispatchers.Main) {
                val wasSpeaking = speaking
                speaking = isSpeaking
                // Hands-free: when Marin finishes on her own, open the mic again.
                if (wasSpeaking && !isSpeaking && !manualStop && autoListen && screen == Screen.CHAT) listenRequest++
            }
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || thinking) return
        stopSpeaking()
        messages += ChatMessage(fromUser = true, text = clean)
        store.saveMessages(messages)
        thinking = true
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
                if (prefs.voiceEnabled) speak(reply.text)
            } catch (e: MarinException) {
                messages += ChatMessage(fromUser = false, text = e.message ?: "Error", isError = true)
            } catch (e: Exception) {
                messages += ChatMessage(fromUser = false, text = "কিছু একটা সমস্যা হয়েছে: ${e.message}\nSomething went wrong.", isError = true)
            } finally {
                thinking = false
            }
        }
    }

    private fun speak(text: String) {
        manualStop = false
        voice.speak(text)
    }

    fun speakMessage(m: ChatMessage) = speak(m.text)

    fun stopSpeaking() {
        manualStop = true
        voice.stop()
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

    fun clearChat() {
        stopSpeaking()
        messages.clear()
        messages += ChatMessage(fromUser = false, text = "নতুন করে শুরু করি! আমি সব মনে রেখেছি কিন্তু 😉\nFresh start! Don't worry, I still remember you.")
        store.saveMessages(messages)
    }

    // ---------- settings ----------

    fun saveSettings() {
        prefs.apiKey = apiKey
        prefs.userName = userName
        prefs.replyLanguage = replyLanguage
        prefs.micLanguage = micLanguage
        prefs.voiceEnabled = voiceEnabled
        prefs.autoListen = autoListen
        prefs.pitch = pitch
        prefs.speechRate = speechRate
        prefs.banglaVoice = banglaVoice
        prefs.englishVoice = englishVoice
        prefs.model = model
        applyVoiceSettings()
    }

    fun toggleMicLanguage() {
        micLanguage = if (micLanguage.startsWith("bn")) "en-US" else "bn-BD"
        prefs.micLanguage = micLanguage
    }

    fun setReplyLang(l: ReplyLanguage) {
        replyLanguage = l
        prefs.replyLanguage = l
    }

    fun testVoice(bangla: Boolean) {
        applyVoiceSettingsFromState()
        manualStop = true
        voice.speak(
            if (bangla) "হাই! আমি মারিন। তোমার সাথে কথা বলতে আমার খুব ভালো লাগে।"
            else "Hi! I'm Marin. I really love talking with you!",
        )
    }

    private fun applyVoiceSettings() {
        voice.pitch = prefs.pitch
        voice.rate = prefs.speechRate
        voice.banglaVoiceName = prefs.banglaVoice
        voice.englishVoiceName = prefs.englishVoice
    }

    private fun applyVoiceSettingsFromState() {
        voice.pitch = pitch
        voice.rate = speechRate
        voice.banglaVoiceName = banglaVoice
        voice.englishVoiceName = englishVoice
    }

    override fun onCleared() {
        voice.shutdown()
        super.onCleared()
    }
}
