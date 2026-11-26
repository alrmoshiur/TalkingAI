package com.marin.talkingai.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marin.talkingai.ai.Gateway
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

enum class Screen { HOME, SETTINGS, MEMORIES, VOICES }

/** What Marin is doing right now; drives her animation and the controls. */
enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

/** Fingerprint of the owner's settings password. */
private const val SETTINGS_PASSWORD_SHA256 = "2c86e2b9524d18f0af0445700d0cc9b87733c23317ca90281edd64c60aac0cd3"

class MarinViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val store = ChatStore(app)
    private val brain = MarinBrain()
    val voice = MarinVoice(app)
    val ears = MarinEars(app)
    /** Azure speech-to-text: works on phones without Google speech services. */
    val cloudEars = com.marin.talkingai.voice.CloudEars()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var requestId = 0
    private val usingCloudEars: Boolean get() = cloudEars.ready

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
    // Another service that speaks the Claude API (used instead of an Anthropic key).
    var useGateway by mutableStateOf(prefs.useGateway)
    var gatewayUrl by mutableStateOf(prefs.gatewayUrl)
    var gatewayKey by mutableStateOf(prefs.gatewayKey)
    var gatewayBearer by mutableStateOf(prefs.gatewayBearer)
    var gatewayModel by mutableStateOf(prefs.gatewayModel)

    /** She has a brain to talk with: an Anthropic key or a gateway. */
    val brainReady: Boolean
        get() = if (useGateway) gatewayUrl.isNotBlank() && gatewayKey.isNotBlank() else apiKey.isNotBlank()
    var userName by mutableStateOf(prefs.userName)
    var replyLanguage by mutableStateOf(prefs.replyLanguage)
    var micLanguage by mutableStateOf(prefs.micLanguage)
    /** Hands-free: she listens by herself (after she speaks, and again whenever you were quiet). */
    var autoListen by mutableStateOf(prefs.autoListen)
    /** Talking over her makes her stop and listen. */
    var bargeIn by mutableStateOf(prefs.bargeIn)
    var bargeSensitivity by mutableStateOf(prefs.bargeSensitivity)
    var nearVoiceOnly by mutableStateOf(prefs.nearVoiceOnly)
    var controlsAlpha by mutableStateOf(prefs.controlsAlpha)
    var controlsHidden by mutableStateOf(prefs.controlsHidden)
        private set
    var settingsUnlocked by mutableStateOf(prefs.settingsUnlocked)
        private set
    /** The app is on screen (not in the background). */
    private var appVisible = true
    private var listenErrors = 0
    /** Your words are being turned into text (she looks thoughtful meanwhile). */
    private var transcribing = false
    private val barge = com.marin.talkingai.voice.BargeIn()
    var showSubtitles by mutableStateOf(prefs.showSubtitles)
    var pitch by mutableStateOf(prefs.pitch)
    var speechRate by mutableStateOf(prefs.speechRate)
    var voiceEngine by mutableStateOf(prefs.voiceEngine)
    var banglaVoice by mutableStateOf(prefs.banglaVoice)
    var englishVoice by mutableStateOf(prefs.englishVoice)
    var azureKey by mutableStateOf(prefs.azureKey)
    var azureRegion by mutableStateOf(prefs.azureRegion)
    /** The character on screen (Marin or Shinobu). */
    internal var character by mutableStateOf(Characters.byId(prefs.character))
        private set
    var azureBanglaVoice by mutableStateOf(prefs.azureBangla(character.id, character.azureBangla))
    var azureEnglishVoice by mutableStateOf(prefs.azureEnglish(character.id, character.azureEnglish))
    var model by mutableStateOf(prefs.model)

    val daysTogether: Long
        get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - prefs.firstMetAt) + 1

    private fun applyGateway() {
        brain.gateway = if (prefs.useGateway && prefs.gatewayUrl.isNotBlank() && prefs.gatewayKey.isNotBlank()) {
            Gateway(prefs.gatewayUrl, prefs.gatewayKey, prefs.gatewayBearer, prefs.gatewayModel)
        } else null
    }

    init {
        // The on-device voice detector (tells your voice from background sound).
        com.marin.talkingai.voice.SileroVad.install(app)
        applyGateway()
        messages.addAll(store.loadMessages(character.id))
        memories.addAll(store.loadMemories())
        applyVoiceSettings()

        barge.herLevel = { voice.outputLevel() }
        barge.onInterrupt = { audio -> onBargeIn(audio) }
        voice.onSpeakingChanged = { speaking ->
            if (speaking) {
                phase = Phase.SPEAKING
                if (handsFreeOn && bargeIn) barge.start()
            } else {
                barge.stop()
                if (phase == Phase.SPEAKING || phase == Phase.THINKING) {
                    phase = Phase.IDLE
                    if (handsFreeOn && !stoppedByUser) startListening()
                }
            }
            if (!speaking) stoppedByUser = false
        }
        voice.onSentence = { subtitle = it }
        // Mood changes inside a reply arrive in step with her voice.
        voice.onMood = { m -> mood = m }
        voice.onVoiceError = { showNotice(it, 7000) }
        // If she couldn't speak at all, at least show what she said.
        voice.onUnspoken = { text -> showNotice("${character.nameBn}: $text", 12000) }

        val onLevel: (Float) -> Unit = { micLevel = it }
        val onPartial: (String) -> Unit = { heardText = it }
        val onRecorded: () -> Unit = {
            if (phase == Phase.LISTENING) {
                transcribing = true
                micLevel = 0f
                phase = Phase.THINKING
            }
        }
        val onResult: (String) -> Unit = { text ->
            micLevel = 0f
            listenErrors = 0
            // Learn how loud your voice is, so background voices can be told apart.
            if (usingCloudEars) cloudEars.lastLevelDb?.let { learnVoiceLevel(it) }
            if (transcribing) {
                transcribing = false
                if (phase == Phase.THINKING) phase = Phase.IDLE
            }
            heardText = text
            send(text)
        }
        val onNothing: (String) -> Unit = { reason ->
            micLevel = 0f
            if (transcribing) {
                transcribing = false
                if (phase == Phase.THINKING) phase = Phase.IDLE
            }
            if (phase == Phase.LISTENING) phase = Phase.IDLE
            heardText = ""
            val quietRetry = handsFreeOn && when (reason) {
                "silence" -> true
                "network", "error" -> ++listenErrors <= 3
                else -> false
            }
            if (quietRetry) {
                // Hands-free: nobody spoke (or a hiccup) — just keep listening, no message.
                ui.postDelayed({ if (handsFreeOn && phase == Phase.IDLE) startListening() }, if (reason == "silence") 250L else 1500L)
            } else when (reason) {
                "network" -> showNotice("ইন্টারনেট দুর্বল, আবার চেষ্টা করুন · Network problem")
                "permission" -> showNotice("মাইক্রোফোনের অনুমতি দিন · Please allow the microphone")
                "language" -> showNotice("এই ভাষায় শোনা যাচ্ছে না · Language not supported here — add an Azure key in Settings")
                "silence" -> showNotice("কিছু শুনতে পাইনি, আবার বড় বোতাম চেপে বলো · I didn't hear anything, tap and speak again")
                "error" -> showNotice("শুনতে সমস্যা হয়েছে, আবার চাপুন · Couldn't hear, tap again")
                "unavailable" -> if (usingCloudEars) {
                    showNotice("মাইক্রোফোন চালু করা যাচ্ছে না — অন্য অ্যাপ মাইক ব্যবহার করছে কিনা দেখুন · Microphone is busy")
                } else {
                    // The phone's recogniser isn't working: try Google's voice-typing window.
                    useDialogMic = true
                    prefs.dialogMic = true
                    dialogMicRequest++
                }
            }
        }
        ears.onLevel = onLevel
        ears.onPartial = onPartial
        ears.onResult = onResult
        ears.onNothing = onNothing
        ears.onRecorded = onRecorded
        cloudEars.onRecorded = onRecorded
        cloudEars.onLevel = onLevel
        cloudEars.onPartial = { heardText = "বুঝছি…" }
        cloudEars.onResult = onResult
        cloudEars.onNothing = onNothing
        cloudEars.onProblem = { msg ->
            micLevel = 0f
            if (transcribing) {
                transcribing = false
                if (phase == Phase.THINKING) phase = Phase.IDLE
            }
            if (phase == Phase.LISTENING) phase = Phase.IDLE
            heardText = ""
            showNotice(msg, 9000)
        }
    }

    /** Details of the last crash or serious error, if any (shown in Settings). */
    var problemReport by mutableStateOf(com.marin.talkingai.data.CrashLog.read(app))
        private set

    fun refreshProblemReport() {
        problemReport = com.marin.talkingai.data.CrashLog.read(getApplication<Application>())
    }

    fun clearProblemReport() {
        com.marin.talkingai.data.CrashLog.clear(getApplication<Application>())
        problemReport = null
    }

    // ---------- the user's own voices (ElevenLabs) ----------

    var elevenKey by mutableStateOf(prefs.elevenKey)
    val myVoices = mutableStateListOf<com.marin.talkingai.data.MyVoice>().apply { addAll(prefs.myVoices) }
    /** Status text while a voice is being made. */
    var voiceWork by mutableStateOf("")
        private set
    var voiceBusy by mutableStateOf(false)
        private set
    var consentRecorded by mutableStateOf(false)
        private set
    var consentRecording by mutableStateOf(false)
        private set
    var consentLevel by mutableStateOf(0f)
        private set
    private val recorder = com.marin.talkingai.voice.AudioTools.Recorder().apply { onLevel = { consentLevel = it } }
    private val consentFile get() = java.io.File(getApplication<Application>().cacheDir, "consent.wav")

    /** Changes whenever a voice is assigned, so the screen refreshes. */
    var voiceAssignTick by mutableStateOf(0)
        private set

    fun customVoiceFor(characterId: String) = prefs.customVoice(characterId)

    // ----- the user's own Gemini voice server -----

    var voiceServerUrl by mutableStateOf(prefs.voiceServerUrl)
    var voiceSource by mutableStateOf(prefs.voiceSource)
    var serverVoice by mutableStateOf(prefs.serverVoice(character.id, character.serverVoice))
    /** null = not tested, "" = testing, "ok", or the problem. */
    var serverTest by mutableStateOf<String?>(null)
        private set

    fun testVoiceServer() {
        saveSettings()
        serverTest = ""
        viewModelScope.launch {
            val problem = voice.server.test(serverVoice, getApplication<Application>().cacheDir)
            serverTest = problem ?: "ok"
            if (problem == null) {
                stoppedByUser = true
                voice.speak("হাই! এখন আমি আপনার ভয়েস সার্ভারের কণ্ঠে কথা বলছি।", "happy")
            }
        }
    }

    // ----- Cartesia (Sonic voices + instant cloning) -----

    var cartesiaKey by mutableStateOf(prefs.cartesiaKey)
    var cartesiaVoice by mutableStateOf(prefs.cartesiaVoice(character.id))
    var cartesiaVoiceName by mutableStateOf(prefs.cartesiaVoiceName(character.id))
    /** Voices loaded from Cartesia for the picker. */
    val cartesiaVoices = mutableStateListOf<com.marin.talkingai.voice.CartesiaVoice>()
    /** null = idle, "" = working, "ok", or the problem. */
    var cartesiaStatus by mutableStateOf<String?>(null)
        private set

    /** Loads Bangla (or English) voices from Cartesia's library. */
    fun loadCartesiaVoices(bangla: Boolean) {
        saveSettings()
        if (!voice.cartesia.ready) {
            cartesiaStatus = "আগে Cartesia key দিন · Paste your Cartesia key first"
            return
        }
        cartesiaStatus = ""
        viewModelScope.launch {
            try {
                val list = voice.cartesia.listVoices(if (bangla) "bn" else "en")
                cartesiaVoices.clear()
                cartesiaVoices.addAll(list)
                cartesiaStatus = if (list.isEmpty()) "কোনো কণ্ঠ পাওয়া যায়নি · No voices found" else "ok"
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                cartesiaStatus = e.message ?: "Cartesia error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                cartesiaStatus = "Cartesia-তে যাওয়া যাচ্ছে না · Can't reach Cartesia: ${e.javaClass.simpleName}"
            }
        }
    }

    fun chooseCartesiaVoice(v: com.marin.talkingai.voice.CartesiaVoice) {
        cartesiaVoice = v.id
        cartesiaVoiceName = v.name
        saveSettings()
    }

    /** Speaks a test line with the chosen Cartesia voice. */
    fun testCartesia() {
        saveSettings()
        if (!voice.cartesia.ready || cartesiaVoice.isBlank()) {
            cartesiaStatus = "Key আর একটা কণ্ঠ বেছে নিন · Add the key and choose a voice"
            return
        }
        cartesiaStatus = ""
        viewModelScope.launch {
            val f = java.io.File(getApplication<Application>().cacheDir, "cartesia_test.wav")
            try {
                voice.cartesia.tts("হাই!", cartesiaVoice.trim(), true, "happy", 1f, f)
                cartesiaStatus = "ok"
                stoppedByUser = true
                voice.speak("হাই! আমি ${character.nameBn}। এখন আমি Cartesia-র কণ্ঠে কথা বলছি। Sounds nice, right?", "happy")
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                cartesiaStatus = e.message ?: "Cartesia error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                cartesiaStatus = "Cartesia-তে যাওয়া যাচ্ছে না · Can't reach Cartesia: ${e.javaClass.simpleName}"
            } finally {
                f.delete()
            }
        }
    }

    /** Instant-clones the user's own voice (file or recording) on Cartesia. */
    fun cloneOnCartesia(name: String, uri: android.net.Uri?) {
        if (voiceBusy) return
        saveSettings()
        if (!voice.cartesia.ready) {
            voiceWork = "আগে Settings-এ Cartesia key দিন · Add your Cartesia key in Settings first"
            return
        }
        voiceBusy = true
        voiceWork = "Cartesia-তে কণ্ঠ ক্লোন হচ্ছে… · Cloning on Cartesia…"
        viewModelScope.launch {
            val app = getApplication<Application>()
            val wav = java.io.File(app.cacheDir, "cartesia_clip.wav")
            try {
                withContext(Dispatchers.IO) {
                    if (uri == null) {
                        sampleFile.copyTo(wav, overwrite = true)
                    } else {
                        // Cartesia takes WAV/MP3/OGG, not MP4/M4A — decode anything to a 60 s WAV.
                        val (pcm, rate) = com.marin.talkingai.voice.VoiceMatch.decode(app, uri, maxSeconds = 60)
                            ?: throw com.marin.talkingai.voice.VoiceException("এই ফাইল থেকে শব্দ পড়া গেল না · Couldn't read sound from this file")
                        val bytes = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        pcm.forEach { bytes.putShort((it.coerceIn(-1f, 1f) * 32767f).toInt().toShort()) }
                        com.marin.talkingai.voice.ElevenLabs.writeWav(wav, bytes.array(), rate)
                    }
                }
                val lang = if (micLanguage.startsWith("bn")) "bn" else "en"
                val id = voice.cartesia.clone(wav, "audio/wav", name.ifBlank { "My voice" }, lang)
                val v = com.marin.talkingai.data.MyVoice(
                    com.marin.talkingai.voice.MarinVoice.CARTESIA + id,
                    name.ifBlank { "My voice" } + " (Cartesia)",
                    System.currentTimeMillis(),
                )
                myVoices += v
                prefs.myVoices = myVoices.toList()
                voiceWork = "✓ Cartesia-তে কণ্ঠ তৈরি হয়েছে। নিচে কোন চরিত্র ব্যবহার করবে বেছে নিন। · Voice cloned — pick a character below."
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                voiceWork = e.message ?: "Error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                voiceWork = "সমস্যা হয়েছে · Problem: ${e.javaClass.simpleName}: ${e.message ?: ""}"
            } finally {
                wav.delete()
                voiceBusy = false
            }
        }
    }

    /** Sends the chosen file (or the recording) to the voice server's clone endpoint. */
    fun cloneOnServer(name: String, uri: android.net.Uri?) {
        if (voiceBusy) return
        saveSettings()
        if (!voice.server.ready) {
            voiceWork = "আগে Settings-এ ভয়েস সার্ভারের লিংক দিন · Add your voice server link in Settings first"
            return
        }
        voiceBusy = true
        voiceWork = "ভয়েস সার্ভারে কণ্ঠ ক্লোন হচ্ছে… · Cloning on your voice server…"
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val sample: Pair<java.io.File, String> = withContext(Dispatchers.IO) {
                    if (uri == null) {
                        sampleFile to "audio/wav"
                    } else {
                        val type = app.contentResolver.getType(uri).orEmpty()
                        if (type.startsWith("video/")) {
                            com.marin.talkingai.voice.AudioTools.extractAudio(app, uri, app.cacheDir)
                                ?: throw com.marin.talkingai.voice.VoiceException("এই ভিডিওতে শব্দ নেই · No sound in this video")
                        } else {
                            val f = java.io.File(app.cacheDir, "server_sample")
                            app.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                            f to type.ifBlank { "audio/mpeg" }
                        }
                    }
                }
                val id = voice.server.clone(sample.first, sample.second, name.ifBlank { "My voice" }, "Made in Marin AI from the owner's own recording")
                val v = com.marin.talkingai.data.MyVoice(com.marin.talkingai.voice.MarinVoice.SERVER + id, name.ifBlank { "My voice" } + " (server)", System.currentTimeMillis())
                myVoices += v
                prefs.myVoices = myVoices.toList()
                voiceWork = "✓ সার্ভারে কণ্ঠ তৈরি হয়েছে (id: $id)। নিচে কোন চরিত্র ব্যবহার করবে বেছে নিন।"
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                voiceWork = e.message ?: "Error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                voiceWork = "সমস্যা হয়েছে · Problem: ${e.javaClass.simpleName}: ${e.message ?: ""}"
            } finally {
                voiceBusy = false
            }
        }
    }

    // ----- Voice Match (free, on the phone) -----

    /** How strongly characters are reshaped towards the user's voice. */
    var matchStrength by mutableStateOf(prefs.matchStrength)

    fun updateMatchStrength(v: Float) {
        matchStrength = v
        prefs.matchStrength = v
        voice.matchStrength = v
    }

    var sampleRecording by mutableStateOf(false)
        private set
    var sampleRecorded by mutableStateOf(false)
        private set
    var sampleLevel by mutableStateOf(0f)
        private set
    private val sampleRecorder = com.marin.talkingai.voice.AudioTools.Recorder().apply { onLevel = { sampleLevel = it } }
    private val sampleFile get() = java.io.File(getApplication<Application>().cacheDir, "my_voice_sample.wav")
    private val profileDir get() = java.io.File(getApplication<Application>().filesDir, "voices").apply { mkdirs() }

    private fun profileFile(id: String) = java.io.File(profileDir, id.removePrefix(com.marin.talkingai.voice.MarinVoice.LOCAL) + ".json")

    private fun loadLocalProfiles() {
        val map = HashMap<String, com.marin.talkingai.voice.VoiceProfile>()
        for (v in myVoices) {
            if (!v.id.startsWith(com.marin.talkingai.voice.MarinVoice.LOCAL)) continue
            val f = profileFile(v.id)
            if (f.exists()) com.marin.talkingai.voice.VoiceProfile.fromJson(f.readText())?.let { map[v.id] = it }
        }
        voice.localProfiles = map
    }

    init {
        // Runs after the voice list above exists.
        loadLocalProfiles()
        voice.matchStrength = prefs.matchStrength
        voice.onProfileUpdated = { id, prof ->
            try { profileFile(id).writeText(prof.toJson()) } catch (_: Exception) {}
        }
    }

    /** Record your own voice for Voice Match (up to 30 s). */
    fun toggleSampleRecording() {
        if (sampleRecording) {
            sampleRecorder.stop()
            return
        }
        if (!hasMicPermission()) {
            voiceWork = "মাইক্রোফোনের অনুমতি দিন · Please allow the microphone"
            return
        }
        stopSpeaking()
        cancelListening()
        sampleRecording = true
        viewModelScope.launch {
            val ok = try { sampleRecorder.record(sampleFile, maxSeconds = 30) } catch (e: Throwable) { false }
            sampleRecording = false
            sampleRecorded = ok
            voiceWork = if (ok) "✓ রেকর্ড হয়েছে · Recorded" else "রেকর্ড হয়নি, আবার চেষ্টা করুন · Recording failed"
        }
    }

    /** Measures the user's voice (from a file, or from the recording) and saves it as a voice. */
    fun createLocalVoice(name: String, uri: android.net.Uri?) {
        if (voiceBusy) return
        voiceBusy = true
        voiceWork = "আপনার কণ্ঠ বিশ্লেষণ হচ্ছে… · Studying your voice…"
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val profile = withContext(Dispatchers.Default) {
                    val audio = if (uri != null) {
                        com.marin.talkingai.voice.VoiceMatch.decode(app, uri)
                    } else {
                        com.marin.talkingai.voice.WavClip.read(sampleFile, "")?.let { c ->
                            FloatArray(c.frames) { c.pcm[it * c.channels] / 32768f } to c.sampleRate
                        }
                    } ?: throw com.marin.talkingai.voice.VoiceException("ফাইলটা পড়া যায়নি বা এতে শব্দ নেই · Couldn't read sound from this file")
                    com.marin.talkingai.voice.VoiceMatch.analyse(audio.first, audio.second)
                } ?: throw com.marin.talkingai.voice.VoiceException(
                    "যথেষ্ট পরিষ্কার কথা পাওয়া যায়নি। অন্তত ১০–২০ সেকেন্ড স্পষ্ট কথা থাকা ফাইল দিন (পেছনে গান ছাড়া)। · Not enough clear speech — use 10–20 s or more of talking without music.",
                )
                // Find the built-in voice closest to the user's (a deep voice starts from a deep one).
                voiceWork = "আপনার কণ্ঠের সবচেয়ে কাছের বেস কণ্ঠ খোঁজা হচ্ছে… · Finding the closest base voice…"
                val tuned = try {
                    voice.chooseBases(profile) { voiceWork = it }
                } catch (e: Exception) {
                    profile
                }
                val id = com.marin.talkingai.voice.MarinVoice.LOCAL + java.util.UUID.randomUUID().toString().take(8)
                profileFile(id).writeText(tuned.toJson())
                val v = com.marin.talkingai.data.MyVoice(id, name.ifBlank { "My voice" }, System.currentTimeMillis())
                myVoices += v
                prefs.myVoices = myVoices.toList()
                loadLocalProfiles()
                sampleRecorded = false
                sampleFile.delete()
                val kind = if (profile.f0 < 165f) "গভীর (deeper)" else "উঁচু (higher)"
                val q = when {
                    profile.quality >= 0.75f -> "ভালো ✓ · good"
                    profile.quality >= 0.45f -> "চলবে · OK — আরও লম্বা/শান্ত রেকর্ডিং দিলে আরও মিলবে"
                    else -> "দুর্বল · weak — শান্ত ঘরে ২০+ সেকেন্ড কথা বলে আবার চেষ্টা করুন"
                }
                fun baseName(b: String) = b.substringAfter('|').ifBlank { "phone voice" }.removeSuffix("Neural")
                voiceWork = "✓ কণ্ঠ তৈরি! গড় পিচ ${profile.f0.toInt()} Hz ($kind), কথার গতি ${"%.1f".format(profile.rate)}/s, " +
                    "রেকর্ডিংয়ের মান: $q।\nবেস কণ্ঠ: বাংলা ${baseName(tuned.baseBn)}, English ${baseName(tuned.baseEn)}।\nনিচে কোন চরিত্র ব্যবহার করবে বেছে নিন।"
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                voiceWork = e.message ?: "Error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                voiceWork = "সমস্যা হয়েছে · Problem: ${e.javaClass.simpleName}: ${e.message ?: ""}"
            } finally {
                voiceBusy = false
            }
        }
    }

    fun toggleConsentRecording() {
        if (consentRecording) {
            recorder.stop()
            return
        }
        if (!hasMicPermission()) {
            voiceWork = "মাইক্রোফোনের অনুমতি দিন · Please allow the microphone"
            return
        }
        stopSpeaking()
        cancelListening()
        consentRecording = true
        viewModelScope.launch {
            val ok = try { recorder.record(consentFile) } catch (e: Throwable) { false }
            consentRecording = false
            consentRecorded = ok
            voiceWork = if (ok) "✓ সম্মতি রেকর্ড হয়েছে · Consent recorded" else "রেকর্ড হয়নি, আবার চেষ্টা করুন · Recording failed, try again"
        }
    }

    fun createVoice(name: String, uri: android.net.Uri) {
        if (voiceBusy) return
        prefs.elevenKey = elevenKey.trim()
        voice.eleven.key = prefs.elevenKey
        if (!voice.eleven.ready) {
            voiceWork = "আগে ElevenLabs API key দিন · Add your ElevenLabs API key first"
            return
        }
        if (!consentRecorded || !consentFile.exists()) {
            voiceWork = "আগে সম্মতির বাক্যটি নিজের কণ্ঠে রেকর্ড করুন · Record the consent sentence first"
            return
        }
        voiceBusy = true
        voiceWork = "ফাইল থেকে কণ্ঠ বের করা হচ্ছে… · Reading the voice from the file…"
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val sample = com.marin.talkingai.voice.AudioTools.extractAudio(app, uri, app.cacheDir)
                    ?: throw com.marin.talkingai.voice.VoiceException("এই ফাইলে কোনো শব্দ পাওয়া যায়নি · No sound found in this file")
                voiceWork = "ElevenLabs-এ কণ্ঠ তৈরি হচ্ছে… (১ মিনিট পর্যন্ত লাগতে পারে)"
                val id = voice.eleven.createVoice(
                    name.ifBlank { "My voice" },
                    listOf(sample, consentFile to "audio/wav"),
                    "Made in Marin AI from the owner's own recording, with a spoken consent sample.",
                )
                val v = com.marin.talkingai.data.MyVoice(id, name.ifBlank { "My voice" }, System.currentTimeMillis())
                myVoices += v
                prefs.myVoices = myVoices.toList()
                consentRecorded = false
                consentFile.delete()
                sample.first.delete()
                voiceWork = "✓ কণ্ঠ তৈরি হয়েছে! নিচে কোন চরিত্র এটা ব্যবহার করবে বেছে নিন · Voice created!"
            } catch (e: com.marin.talkingai.voice.VoiceException) {
                voiceWork = e.message ?: "Error"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                voiceWork = "সমস্যা হয়েছে · Problem: ${e.javaClass.simpleName}: ${e.message ?: ""}"
            } finally {
                voiceBusy = false
            }
        }
    }

    fun assignVoice(characterId: String, voiceId: String) {
        prefs.setCustomVoice(characterId, voiceId)
        voiceAssignTick++
        applyVoiceSettings()
        voiceWork = if (voiceId.isBlank()) "স্বাভাবিক কণ্ঠে ফিরে গেছে · Back to the normal voice" else "✓ সেট হয়েছে · Set"
    }

    fun testMyVoice(voiceId: String) {
        prefs.elevenKey = elevenKey.trim()
        voice.eleven.key = prefs.elevenKey
        stoppedByUser = true
        voice.speak("হাই! এখন আমি এই কণ্ঠে কথা বলছি। Hi, this is how I sound now!", "happy", voiceOverride = voiceId)
    }

    fun deleteVoice(v: com.marin.talkingai.data.MyVoice) {
        if (v.id.startsWith(com.marin.talkingai.voice.MarinVoice.LOCAL)) profileFile(v.id).delete()
        myVoices.remove(v)
        prefs.myVoices = myVoices.toList()
        Characters.ALL.forEach { c -> if (prefs.customVoice(c.id) == v.id) prefs.setCustomVoice(c.id, "") }
        voiceAssignTick++
        applyVoiceSettings()
        loadLocalProfiles()
        when {
            v.id.startsWith(com.marin.talkingai.voice.MarinVoice.LOCAL) || v.id.startsWith(com.marin.talkingai.voice.MarinVoice.SERVER) -> {}
            v.id.startsWith(com.marin.talkingai.voice.MarinVoice.CARTESIA) ->
                viewModelScope.launch { voice.cartesia.deleteVoice(v.id.removePrefix(com.marin.talkingai.voice.MarinVoice.CARTESIA)) }
            else -> viewModelScope.launch { voice.eleven.deleteVoice(v.id) }
        }
    }

    /** Switch to another character: her own conversation, voice and pictures. */
    internal fun switchCharacter(c: Character) {
        if (c.id == character.id) return
        requestId++
        stoppedByUser = true
        voice.stop()
        ears.stop()
        cloudEars.stop()
        store.saveMessages(character.id, messages)
        character = c
        prefs.character = c.id
        messages.clear()
        messages.addAll(store.loadMessages(c.id))
        azureBanglaVoice = prefs.azureBangla(c.id, c.azureBangla)
        serverVoice = prefs.serverVoice(c.id, c.serverVoice)
        cartesiaVoice = prefs.cartesiaVoice(c.id)
        cartesiaVoiceName = prefs.cartesiaVoiceName(c.id)
        azureEnglishVoice = prefs.azureEnglish(c.id, c.azureEnglish)
        applyVoiceSettings()
        phase = Phase.IDLE
        mood = "happy"
        heardText = ""
        lastReply = ""
        greeted = false
        greetOnce()
    }

    /** The user's name: from Settings, or what she remembered from your talks. */
    private fun knownName(): String? {
        prefs.userName.trim().takeIf { it.isNotEmpty() }?.let { return it }
        val patterns = listOf(
            Regex("(?i)(?:user'?s?|their|friend'?s?|my)\\s+name\\s+is\\s+([\\p{L}][\\p{L}.\\-]{1,20})"),
            Regex("(?i)(?:called|named)\\s+([\\p{L}][\\p{L}.\\-]{1,20})"),
            Regex("নাম\\s*(?:হলো|হল|হচ্ছে|:)?\\s*([\\p{L}\\p{M}]{2,20})"),
        )
        for (m in memories.reversed()) {
            for (p in patterns) {
                val name = p.find(m.text)?.groupValues?.getOrNull(1)?.trim('.', ',', '!', ' ')
                if (!name.isNullOrBlank() && name.lowercase() !in setOf("is", "the", "marin", "shinobu")) return name
            }
        }
        return null
    }

    /** Say hello once when the app opens. */
    fun greetOnce() {
        if (greeted) return
        greeted = true
        if (problemReport != null) showNotice("আগের বার একটা সমস্যা হয়েছিল। Settings → Problem report দেখুন · A problem report is waiting in Settings", 8000)
        viewModelScope.launch {
            delay(1200)
            if (phase != Phase.IDLE) return@launch
            val c = character
            val greeting = when {
                messages.isEmpty() -> c.greetingNew
                else -> c.greetingBack.format(knownName() ?: "বন্ধু")
            }
            if (messages.isEmpty()) {
                messages += ChatMessage(fromUser = false, text = greeting)
                store.saveMessages(character.id, messages)
            }
            mood = "happy"
            lastReply = greeting
            if (!brainReady) stoppedByUser = true // don't open the mic before setup
            voice.speak(greeting, mood)
        }
    }

    // ---------- talking ----------

    /** The big button: listen, finish listening, or interrupt Marin and listen. */
    fun onTalkButton() {
        when (phase) {
            Phase.IDLE -> startListening()
            Phase.LISTENING -> if (usingCloudEars) cloudEars.finish() else ears.finish()
            Phase.SPEAKING -> startListening()
            Phase.THINKING -> {}
        }
    }

    /** When true, the Google voice-typing window is used instead of the in-app listener. */
    var useDialogMic by mutableStateOf(prefs.dialogMic)
    /** Incremented to ask the screen to open the Google voice-typing window. */
    var dialogMicRequest by mutableStateOf(0)
        private set
    var dialogMicHandled = 0

    fun hasMicPermission() = androidx.core.content.ContextCompat.checkSelfPermission(
        getApplication<Application>(), android.Manifest.permission.RECORD_AUDIO,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** True when she should keep listening by herself. */
    private val handsFreeOn: Boolean
        get() = autoListen && appVisible && screen == Screen.HOME && brainReady && hasMicPermission()

    /** You started talking while she was speaking: she stops and listens. */
    private fun onBargeIn(audio: ShortArray) {
        if (phase != Phase.SPEAKING) return
        startListening(audio)
    }

    /** The app went to the background or came back. */
    fun onAppVisible(visible: Boolean) {
        appVisible = visible
        if (!visible) {
            barge.stop()
            if (phase == Phase.LISTENING) cancelListening()
        } else if (handsFreeOn && phase == Phase.IDLE && greeted) {
            ui.postDelayed({ if (handsFreeOn && phase == Phase.IDLE) startListening() }, 700L)
        }
    }

    /** Leaving / returning to the main screen pauses / resumes hands-free listening. */
    fun onScreenChanged() {
        if (screen != Screen.HOME) {
            barge.stop()
            if (phase == Phase.LISTENING) cancelListening()
        } else if (handsFreeOn && phase == Phase.IDLE && greeted) {
            ui.postDelayed({ if (handsFreeOn && phase == Phase.IDLE) startListening() }, 600L)
        }
    }

    fun hideControls(hidden: Boolean) {
        controlsHidden = hidden
        prefs.controlsHidden = hidden
    }

    fun updateControlsAlpha(v: Float) {
        controlsAlpha = v.coerceIn(0.15f, 1f)
        prefs.controlsAlpha = controlsAlpha
    }

    /** Settings are protected by the owner's password (checked by its fingerprint, not stored as text). */
    fun tryUnlockSettings(password: String): Boolean {
        val md = java.security.MessageDigest.getInstance("SHA-256").digest(password.trim().toByteArray(Charsets.UTF_8))
        val hex = md.joinToString("") { "%02x".format(it) }
        if (hex != SETTINGS_PASSWORD_SHA256) return false
        settingsUnlocked = true
        prefs.settingsUnlocked = true
        return true
    }

    fun startListening(preroll: ShortArray? = null) {
        if (phase == Phase.THINKING) return
        barge.stop()
        if (voice.isSpeaking) {
            stoppedByUser = true
            voice.stop()
        }
        heardText = ""
        micLevel = 0f
        if (usingCloudEars) {
            if (!hasMicPermission()) {
                showNotice("মাইক্রোফোনের অনুমতি দিন · Please allow the microphone")
                phase = Phase.IDLE
                return
            }
            phase = Phase.LISTENING
            cloudEars.start(micLanguage, preroll)
            return
        }
        if (!useDialogMic && !ears.available) {
            // No speech service on this phone at all.
            showNotice("এই ফোনে Google ভয়েস সার্ভিস নেই। Settings-এ ফ্রি Azure Speech key দিলে সব ফোনে কাজ করবে · Add a free Azure Speech key in Settings", 10000)
        }
        if (useDialogMic || !ears.available) {
            phase = Phase.IDLE
            dialogMicRequest++
            return
        }
        phase = Phase.LISTENING
        try {
            ears.start(micLanguage)
        } catch (e: Throwable) {
            phase = Phase.IDLE
            useDialogMic = true
            dialogMicRequest++
        }
    }

    /** Text from the Google voice-typing window. */
    fun onDialogResult(text: String?) {
        if (text.isNullOrBlank()) {
            showNotice("কিছু শুনতে পাইনি · I didn't hear anything")
        } else {
            heardText = text
            send(text)
        }
    }

    fun cancelListening() {
        barge.stop()
        ears.stop()
        cloudEars.stop()
        micLevel = 0f
        if (transcribing) {
            transcribing = false
            if (phase == Phase.THINKING) phase = Phase.IDLE
        }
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
        cloudEars.stop()
        messages += ChatMessage(fromUser = true, text = clean)
        store.saveMessages(character.id, messages)
        phase = Phase.THINKING
        mood = "thinking"
        val myId = ++requestId
        var stream: kotlinx.coroutines.channels.SendChannel<String>? = null
        // Sentences arrive while the reply is still being written; speak them right away.
        val onMoodCb: (String) -> Unit = { m -> ui.post { if (myId == requestId) mood = m } }
        val onSentenceCb: (String) -> Unit = { sentence ->
            ui.post {
                if (myId == requestId) {
                    val moodMark = sentence.startsWith(com.marin.talkingai.ai.MarinBrain.MOOD_MARK)
                    if (moodMark && stream == null) {
                        mood = sentence.removePrefix(com.marin.talkingai.ai.MarinBrain.MOOD_MARK)
                        return@post
                    }
                    if (stream == null) {
                        warnIfMuted()
                        stoppedByUser = false
                        stream = voice.speakStream(if (mood == "thinking") "calm" else mood)
                    }
                    stream?.trySend(sentence)
                }
            }
        }
        viewModelScope.launch {
            try {
                val reply = kotlinx.coroutines.withTimeoutOrNull(100_000) {
                    withContext(Dispatchers.IO) {
                        brain.reply(
                            apiKey = prefs.apiKey,
                            model = prefs.model,
                            history = messages.toList(),
                            memories = memories.toList(),
                            userName = prefs.userName,
                            language = prefs.replyLanguage,
                            firstMetAt = prefs.firstMetAt,
                            onMood = onMoodCb,
                            onSentence = onSentenceCb,
                            persona = character.persona,
                        )
                    }
                } ?: throw MarinException("উত্তর আসতে অনেক দেরি হচ্ছে। ইন্টারনেট দেখে আবার চেষ্টা করুন · No reply in time — check the internet and try again.")
                messages += ChatMessage(fromUser = false, text = reply.text)
                store.saveMessages(character.id, messages)
                addMemories(reply.newMemories, taughtByUser = false)
                mood = reply.mood
                lastReply = reply.text
                heardText = ""
                // Posted after the last sentence, so the stream gets everything first.
                ui.post {
                    if (myId != requestId) return@post
                    val st = stream
                    if (st != null) {
                        st.close()
                    } else if (MarinVoice.cleanForSpeech(reply.text).isNotBlank()) {
                        warnIfMuted()
                        voice.speak(reply.text, reply.mood)
                    } else {
                        phase = Phase.IDLE
                    }
                }
            } catch (e: MarinException) {
                fail(e.message ?: "Error")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Never crash: show the problem and keep a report for Settings.
                com.marin.talkingai.data.CrashLog.record(getApplication<Application>(), "Reply failed", e)
                fail("সমস্যা হয়েছে · Problem: ${e.javaClass.simpleName}: ${e.message ?: ""}\nSettings → Problem report")
            }
        }
    }

    /** Tells the user when the media volume is off (a common reason for "she's silent"). */
    private fun warnIfMuted() {
        try {
            val am = getApplication<Application>().getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
                showNotice("ফোনের মিডিয়া ভলিউম বন্ধ! ভলিউম বাড়ান 🔊 · Media volume is off — turn it up", 8000)
            }
        } catch (_: Exception) {}
    }

    private fun fail(message: String) {
        requestId++
        // Drop the unanswered message so it isn't sent twice next time.
        if (messages.lastOrNull()?.fromUser == true) messages.removeAt(messages.lastIndex)
        store.saveMessages(character.id, messages)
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
        store.saveMessages(character.id, messages)
    }

    // ---------- settings ----------

    /** null = not tested, "" = testing, "ok" = works, anything else = the problem. */
    var keyTest by mutableStateOf<String?>(null)
        private set

    fun testApiKey() {
        saveSettings()
        apiKey = Prefs.cleanKey(apiKey)
        keyTest = ""
        val key = apiKey
        val m = model
        viewModelScope.launch {
            val problem = try {
                withContext(Dispatchers.IO) { brain.testKey(key, m) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.marin.talkingai.data.CrashLog.record(getApplication<Application>(), "Key test failed", e)
                "${e.javaClass.simpleName}: ${e.message ?: ""}"
            }
            keyTest = problem ?: "ok"
            if (problem == null) saveSettings()
        }
    }

    fun saveSettings() {
        apiKey = Prefs.cleanKey(apiKey)
        prefs.apiKey = apiKey
        prefs.useGateway = useGateway
        prefs.gatewayUrl = Gateway.normalise(gatewayUrl)
        gatewayUrl = prefs.gatewayUrl
        prefs.gatewayKey = gatewayKey
        gatewayKey = prefs.gatewayKey
        prefs.gatewayBearer = gatewayBearer
        prefs.gatewayModel = gatewayModel.trim()
        applyGateway()
        prefs.userName = userName
        prefs.replyLanguage = replyLanguage
        prefs.micLanguage = micLanguage
        prefs.autoListen = autoListen
        prefs.bargeIn = bargeIn
        prefs.bargeSensitivity = bargeSensitivity
        prefs.nearVoiceOnly = nearVoiceOnly
        prefs.showSubtitles = showSubtitles
        prefs.pitch = pitch
        prefs.speechRate = speechRate
        prefs.voiceEngine = voiceEngine
        prefs.banglaVoice = banglaVoice
        prefs.englishVoice = englishVoice
        prefs.azureKey = azureKey
        prefs.azureRegion = azureRegion
        prefs.setAzureBangla(character.id, azureBanglaVoice)
        prefs.setAzureEnglish(character.id, azureEnglishVoice)
        prefs.model = model
        prefs.voiceServerUrl = voiceServerUrl.trim()
        prefs.voiceSource = voiceSource
        prefs.setServerVoice(character.id, serverVoice)
        prefs.cartesiaKey = cartesiaKey
        cartesiaKey = prefs.cartesiaKey
        prefs.setCartesiaVoice(character.id, cartesiaVoice.trim())
        prefs.setCartesiaVoiceName(character.id, cartesiaVoiceName)
        prefs.dialogMic = useDialogMic
        prefs.elevenKey = elevenKey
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
        val p = (if (fromState) pitch else prefs.pitch) + character.pitchShift
        val r = (if (fromState) speechRate else prefs.speechRate) + character.rateShift
        voice.phone.pitch = p
        voice.phone.rate = r
        voice.phone.banglaVoiceName = if (fromState) banglaVoice else prefs.banglaVoice
        voice.phone.englishVoiceName = if (fromState) englishVoice else prefs.englishVoice
        voice.azure.pitch = p
        voice.azure.rate = r
        voice.azure.key = (if (fromState) azureKey else prefs.azureKey).trim()
        voice.azure.region = (if (fromState) azureRegion else prefs.azureRegion).trim().lowercase()
        voice.azure.banglaVoice = if (fromState) azureBanglaVoice else prefs.azureBangla(character.id, character.azureBangla)
        voice.azure.englishVoice = if (fromState) azureEnglishVoice else prefs.azureEnglish(character.id, character.azureEnglish)
        voice.eleven.key = prefs.elevenKey
        voice.customVoiceId = prefs.customVoice(character.id)
        voice.server.baseUrl = (if (fromState) voiceServerUrl else prefs.voiceServerUrl).trim()
        voice.serverVoice = if (fromState) serverVoice else prefs.serverVoice(character.id, character.serverVoice)
        voice.resetWarnings()
        // With an Azure key, both her voice and her hearing use Azure (works on every phone).
        val source = if (fromState) voiceSource else prefs.voiceSource
        voice.useAzure = voice.azure.key.isNotBlank() && (source == "auto" || source == "azure")
        voice.allowServer = source == "auto" || source == "server"
        voice.cartesia.key = if (fromState) cartesiaKey.trim() else prefs.cartesiaKey
        voice.cartesiaVoice = (if (fromState) cartesiaVoice else prefs.cartesiaVoice(character.id)).trim()
        voice.allowCartesia = source == "auto" || source == "cartesia"
        cloudEars.key = voice.azure.key
        cloudEars.region = voice.azure.region
        applyListening()
    }

    private fun applyListening() {
        val lv = prefs.voiceLevelDb
        val level = if (prefs.nearVoiceOnly && !lv.isNaN()) lv.toDouble() else null
        cloudEars.userLevelDb = level
        barge.userLevelDb = level
        barge.sensitivity = prefs.bargeSensitivity
    }

    private fun learnVoiceLevel(db: Double) {
        if (db < -70 || db > -3) return
        val old = prefs.voiceLevelDb
        val next = if (old.isNaN()) db else old * 0.75 + db * 0.25
        prefs.voiceLevelDb = next.toFloat()
        applyListening()
    }

    /** Forget the learned voice level (e.g. after changing phone position or room). */
    fun resetVoiceLevel() {
        prefs.voiceLevelDb = Float.NaN
        applyListening()
        showNotice("কণ্ঠের মাত্রা নতুন করে শিখবে · She'll learn your voice level again")
    }

    override fun onCleared() {
        barge.stop()
        ears.stop()
        cloudEars.stop()
        voice.shutdown()
        super.onCleared()
    }
}
