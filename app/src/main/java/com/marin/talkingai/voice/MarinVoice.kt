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
import kotlin.math.pow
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
    /** The user's own Gemini voice server, and the voice the current character uses on it. */
    val server = VoiceServer()
    var serverVoice = ""
    var serverStyle = "natural"
    /** False = never use the voice server (e.g. "unlimited phone voice" mode). */
    @Volatile var allowServer = true
    /** After the server's quota runs out, rest it for a while and use the phone voice. */
    @Volatile private var serverRestUntil = 0L
    private val useServer: Boolean
        get() = allowServer && server.ready && serverVoice.isNotBlank() && System.currentTimeMillis() > serverRestUntil
    @Volatile private var serverWarned = false
    /** Cartesia Sonic voice (needs the user's Cartesia key), and the voice id the current character uses. */
    val cartesia = Cartesia()
    var cartesiaVoice = ""
    /** False = never use Cartesia (another voice source was chosen). */
    @Volatile var allowCartesia = true
    @Volatile private var cartesiaRestUntil = 0L
    @Volatile private var cartesiaWarned = false
    private val useCartesia: Boolean
        get() = allowCartesia && cartesia.ready && cartesiaVoice.isNotBlank() && System.currentTimeMillis() > cartesiaRestUntil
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

    /**
     * How loud she is coming out of the speaker right now (RMS / full scale, max over the
     * last 250 ms), for telling her own echo apart from the user's voice.
     */
    fun outputLevel(): Float {
        val t = track
        val c = clip
        if (t != null && c != null) {
            val head = try { t.playbackHeadPosition } catch (e: Exception) { return 0f }
            return c.loudnessBefore(head)
        }
        // Spoken directly by the phone engine: only an estimate from the mouth movement.
        return if (phone.directSpeaking) mouth().first * 0.15f else 0f
    }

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
                val cloud = useAzure || useServer || useCartesia ||
                    (activeVoiceId.isNotBlank() && !activeVoiceId.startsWith(LOCAL) && (eleven.ready || server.ready || cartesia.ready))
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
                        takeFocus()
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
                dropFocus()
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
        // Same sentence, same voice → play the saved audio (instant, and no extra voice quota).
        val cached = File(ttsCache, cacheKey(text, bangla, mood) + ".wav")
        if (cached.exists()) {
            WavClip.read(cached, text)?.takeIf { !it.isSilent }?.let {
                cached.setLastModified(System.currentTimeMillis())
                return it
            }
        }
        return try {
            val ok = synthOne(text, bangla, mood, f)
            val c = if (ok) WavClip.read(f, text)?.takeIf { !it.isSilent } else null
            if (c != null) {
                try {
                    f.copyTo(cached, overwrite = true)
                    trimCache()
                } catch (_: Exception) {}
            }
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
                if (synthMatched(activeVoiceId, text, bangla, mood, out, local)) return true
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("Voice Match error — using the normal voice") }
            }
        }
        // A voice cloned on the user's own voice server.
        if (activeVoiceId.startsWith(SERVER) && server.ready) {
            if (serverSpeak(text, activeVoiceId.removePrefix(SERVER), out)) return true
        }
        // A voice cloned on Cartesia.
        if (activeVoiceId.startsWith(CARTESIA) && cartesia.ready) {
            if (cartesiaSpeak(text, activeVoiceId.removePrefix(CARTESIA), bangla, mood, out)) return true
        }
        if (activeVoiceId.isNotBlank() && !activeVoiceId.startsWith(LOCAL) && !activeVoiceId.startsWith(SERVER) &&
            !activeVoiceId.startsWith(CARTESIA) && eleven.ready
        ) {
            try {
                if (eleven.synth(activeVoiceId, text, bangla, mood, out)) return true
            } catch (e: VoiceException) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("${e.message} — using the normal voice") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onVoiceError?.invoke("ElevenLabs unreachable — using the normal voice") }
            }
        }
        // The character's Cartesia voice (best quality when a key is set).
        if (useCartesia && cartesiaSpeak(text, cartesiaVoice, bangla, mood, out)) return true
        // The character's voice on the user's Gemini voice server.
        if (useServer && serverSpeak(text, serverVoice, out)) return true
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

    private suspend fun serverSpeak(text: String, voiceId: String, out: File): Boolean {
        if (System.currentTimeMillis() < serverRestUntil) return false
        return try {
            server.tts(text, voiceId, serverStyle, azure.rate, out)
        } catch (e: QuotaException) {
            // Like the web app: quota finished → unlimited phone voice (for 10 minutes, then try again).
            serverRestUntil = System.currentTimeMillis() + 10 * 60_000L
            withContext(Dispatchers.Main) {
                onVoiceError?.invoke("Gemini কোটা আপাতত শেষ — ১০ মিনিট ফোনের আনলিমিটেড কণ্ঠে কথা বলছি · Gemini quota used up, using the phone's unlimited voice")
            }
            false
        } catch (e: Exception) {
            if (!serverWarned) {
                serverWarned = true
                val msg = (e as? VoiceException)?.message ?: "Voice server unreachable"
                withContext(Dispatchers.Main) { onVoiceError?.invoke("$msg — using the other voice") }
            }
            false
        }
    }

    private suspend fun cartesiaSpeak(text: String, voiceId: String, bangla: Boolean, mood: String, out: File): Boolean {
        if (System.currentTimeMillis() < cartesiaRestUntil) return false
        return try {
            cartesia.tts(text, voiceId, bangla, mood, azure.rate, out)
        } catch (e: QuotaException) {
            cartesiaRestUntil = System.currentTimeMillis() + 10 * 60_000L
            withContext(Dispatchers.Main) {
                onVoiceError?.invoke("${e.message} — ১০ মিনিট অন্য কণ্ঠে কথা বলছি · using another voice for 10 minutes")
            }
            false
        } catch (e: Exception) {
            if (!cartesiaWarned) {
                cartesiaWarned = true
                val msg = (e as? VoiceException)?.message ?: "Cartesia unreachable"
                withContext(Dispatchers.Main) { onVoiceError?.invoke("$msg — using the other voice") }
            }
            false
        }
    }

    /** Lets a voice-server error be shown again (after settings change). */
    fun resetWarnings() {
        serverWarned = false
        serverRestUntil = 0L
        cartesiaWarned = false
        cartesiaRestUntil = 0L
    }

    /** Normal voice (Azure or phone) with an exact pitch factor, optionally a specific voice. */
    private suspend fun synthBase(
        text: String,
        bangla: Boolean,
        mood: String,
        out: File,
        pitch: Float,
        base: String = "",
        rateMul: Float = 1f,
    ): Boolean {
        val engine = base.substringBefore('|', "")
        val name = base.substringAfter('|', "").ifBlank { null }
        if (useAzure && engine != "phone") {
            try {
                if (azure.synth(text, bangla, mood, out, pitch, if (engine == "azure") name else null, rateMul)) return true
            } catch (_: Exception) {}
        }
        return phone.synth(text, bangla, mood, out, pitch, if (engine == "phone") name else null, rateMul)
    }

    // ------------------------------------------------------------------ Voice Match

    /** How strongly to reshape towards the user's voice (0 = not at all, 1 = fully). */
    @Volatile var matchStrength = 1f
    /** Called (on the main thread) when a voice profile gained its chosen base voices. */
    var onProfileUpdated: ((String, VoiceProfile) -> Unit)? = null

    private val calibFile = File(context.filesDir, "voice_calibration.json")
    private val pitchFix = java.util.concurrent.ConcurrentHashMap<String, Float>()
    private val basesTried = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    init {
        // Calibrations are kept between sessions: no extra voice requests after the first time.
        try {
            if (calibFile.exists()) {
                val o = org.json.JSONObject(calibFile.readText())
                for (k in o.keys()) VoiceProfile.fromJson(o.getString(k))?.let { calibration[k] = it }
            }
        } catch (_: Exception) {}
    }

    private fun saveCalibration() {
        try {
            val o = org.json.JSONObject()
            calibration.forEach { (k, v) -> o.put(k, v.toJson()) }
            calibFile.writeText(o.toString())
        } catch (_: Exception) {}
    }

    private fun engineName() = if (useAzure) "azure" else "phone"

    private fun calibKey(base: String, bangla: Boolean) =
        "$base|${if (bangla) "bn" else "en"}|${if (useAzure) azure.rate else phone.rate}"

    /** Measures how a base voice sounds (once; saved). [base] = "engine|voiceName". */
    private suspend fun calibrate(base: String, bangla: Boolean): VoiceProfile? {
        val key = calibKey(base, bangla)
        calibration[key]?.let { return it }
        val f = File(cacheDir, "calib.wav")
        try {
            val text = if (bangla) CALIB_BN else CALIB_EN
            if (!synthBase(text, bangla, "calm", f, 1f, base)) return null
            val c = WavClip.read(f, text) ?: return null
            if (c.isSilent) return null
            val floats = FloatArray(c.frames) { c.pcm[it * c.channels] / 32768f }
            val prof = withContext(Dispatchers.Default) { VoiceMatch.analyse(floats, c.sampleRate) } ?: return null
            calibration[key] = prof
            saveCalibration()
            return prof
        } catch (e: Exception) {
            return null
        } finally {
            f.delete()
        }
    }

    /** Built-in voices that can serve as the starting point for the user's voice. */
    private fun candidates(bangla: Boolean): List<String> {
        return if (useAzure) {
            (if (bangla) AZURE_BN_BASES else AZURE_EN_BASES).map { "azure|$it" }
        } else {
            val names = phone.voicesFor(bangla).map { it.name }.take(6)
            if (names.isEmpty()) listOf("phone|") else names.map { "phone|$it" }
        }
    }

    /**
     * Tries the available male and female voices and keeps, per language, the
     * one closest to the user's voice — so a deep voice starts from a deep one.
     */
    suspend fun chooseBases(user: VoiceProfile, onProgress: (String) -> Unit = {}): VoiceProfile {
        fun best(bangla: Boolean, list: List<String>): String {
            var bestBase = ""
            var bestD = Double.MAX_VALUE
            for (b in list) {
                val c = calibration[calibKey(b, bangla)] ?: continue
                val d = VoiceMatch.distance(user, c)
                if (d < bestD) {
                    bestD = d
                    bestBase = b
                }
            }
            return bestBase
        }
        val bnList = candidates(true)
        val enList = candidates(false)
        var done = 0
        val total = bnList.size + enList.size
        for (b in bnList) {
            withContext(Dispatchers.Main) { onProgress("বেস কণ্ঠ পরীক্ষা হচ্ছে ${++done}/$total · Trying base voices…") }
            calibrate(b, true)
        }
        for (b in enList) {
            withContext(Dispatchers.Main) { onProgress("বেস কণ্ঠ পরীক্ষা হচ্ছে ${++done}/$total · Trying base voices…") }
            calibrate(b, false)
        }
        return user.withBases(best(true, bnList), best(false, enList))
    }

    /** The base voice to reshape for this sentence (choosing one the first time if needed). */
    private suspend fun baseFor(id: String, user: VoiceProfile, bangla: Boolean): Pair<String, VoiceProfile>? {
        var prof = user
        var base = if (bangla) prof.baseBn else prof.baseEn
        if ((base.isBlank() || base.substringBefore('|') != engineName()) && basesTried.add(id + engineName())) {
            // Engine changed (e.g. an Azure key was added) or no base chosen yet (tried once per session).
            prof = chooseBases(user)
            val p = prof
            withContext(Dispatchers.Main) { onProfileUpdated?.invoke(id, p) }
            localProfiles = localProfiles + (id to prof)
            base = if (bangla) prof.baseBn else prof.baseEn
        }
        if (base.isBlank() || base.substringBefore('|') != engineName()) return null
        val calib = calibrate(base, bangla) ?: return null
        return base to calib
    }

    /** Speaks with a built-in voice reshaped to the user's own voice (free, on the phone). */
    private suspend fun synthMatched(id: String, text: String, bangla: Boolean, mood: String, out: File, user: VoiceProfile): Boolean {
        val (base, tts) = baseFor(id, user, bangla) ?: return false
        val k = matchStrength.coerceIn(0f, 1f).toDouble()
        val alphaFull = VoiceMatch.bestAlpha(user, tts)
        val alpha = 1.0 + k * (alphaFull - 1.0)
        val gains = VoiceMatch.eqGains(user, tts, alpha).map { (it * k).toFloat() }.toFloatArray()
        // Target pitch between the base voice (k = 0) and the user's (k = 1), with a learned correction.
        val target = tts.f0 * (user.f0 / tts.f0).toDouble().pow(k).toFloat()
        val fix = pitchFix[base + bangla] ?: 1f
        val pitch = (target / (tts.f0 * alpha) * fix).toFloat().coerceIn(0.5f, 2.0f)
        // Speaking speed like the user's (gently).
        val rateMul = if (user.rate > 0f && tts.rate > 0f) {
            (1f + 0.5f * k.toFloat() * (user.rate / tts.rate - 1f)).coerceIn(0.85f, 1.2f)
        } else 1f
        val raw = File(out.parentFile, out.name + ".raw.wav")
        try {
            if (!synthBase(text, bangla, mood, raw, pitch, base, rateMul)) return false
            val c = WavClip.read(raw, text) ?: return false
            val mono = if (c.channels == 1) c.pcm else ShortArray(c.frames) { c.pcm[it * c.channels] }
            val shaped = withContext(Dispatchers.Default) { VoiceMatch.process(mono, c.sampleRate, alpha, gains) }
            val bytes = java.nio.ByteBuffer.allocate(shaped.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            shaped.forEach { bytes.putShort(it) }
            ElevenLabs.writeWav(out, bytes.array(), c.sampleRate)
            // Self-check: measure the pitch we actually got and correct the next sentence.
            withContext(Dispatchers.Default) {
                val x = VoiceMatch.resample(FloatArray(shaped.size) { shaped[it] / 32768f }, c.sampleRate, VoiceMatch.ANALYSIS_RATE)
                VoiceMatch.medianF0(x)?.let { got ->
                    val ratio = (target / got).coerceIn(0.85f, 1.18f)
                    val old = pitchFix[base + bangla] ?: 1f
                    pitchFix[base + bangla] = (old * kotlin.math.sqrt(ratio)).coerceIn(0.8f, 1.25f)
                }
            }
            return true
        } finally {
            raw.delete()
        }
    }

    // ------------------------------------------------------------------ cache + focus

    private val ttsCache = File(context.cacheDir, "tts_cache").apply { mkdirs() }

    private fun cacheKey(text: String, bangla: Boolean, mood: String): String {
        val raw = listOf(
            "v4", engineName(), if (bangla) azure.banglaVoice else azure.englishVoice,
            if (useServer) server.baseUrl + serverVoice + serverStyle else "",
            if (useCartesia) "cartesia:$cartesiaVoice" else "",
            phone.banglaVoiceName, phone.englishVoiceName, azure.pitch, azure.rate, phone.pitch, phone.rate,
            activeVoiceId, matchStrength, mood, text,
        ).joinToString("|")
        val md = java.security.MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun trimCache() {
        val files = ttsCache.listFiles() ?: return
        if (files.size <= 120) return
        files.sortedBy { it.lastModified() }.take(files.size - 120).forEach { it.delete() }
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    private var focusRequest: android.media.AudioFocusRequest? = null

    /** Other apps' sound gets quieter while she talks. */
    private fun takeFocus() {
        try {
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                .build()
            audioManager.requestAudioFocus(req)
            focusRequest = req
        } catch (_: Exception) {}
    }

    private fun dropFocus() {
        try { focusRequest?.let { audioManager.abandonAudioFocusRequest(it) } } catch (_: Exception) {}
        focusRequest = null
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
        /** Ids of voices cloned on the user's voice server start with this. */
        const val SERVER = "srv:"
        /** Ids of voices cloned on Cartesia start with this. */
        const val CARTESIA = "cart:"
        private const val CALIB_BN = "আজ আকাশটা খুব সুন্দর, চলো একটু গল্প করি আর মন খুলে হাসি। তুমি কেমন আছ?"
        private const val CALIB_EN = "Hello there! Today is a lovely day, and I would really love to chat with you for a while."

        /** Base voices tried for Voice Match: women's and men's, Bangladesh and India / US. */
        private val AZURE_BN_BASES = listOf("bn-BD-NabanitaNeural", "bn-BD-PradeepNeural", "bn-IN-TanishaaNeural", "bn-IN-BashkarNeural")
        private val AZURE_EN_BASES = listOf("en-US-AvaNeural", "en-US-EmmaNeural", "en-US-AndrewNeural", "en-US-GuyNeural")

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
