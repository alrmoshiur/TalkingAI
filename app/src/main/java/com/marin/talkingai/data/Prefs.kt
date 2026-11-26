package com.marin.talkingai.data

import android.content.Context

/** Reply language the user prefers Marin to answer in. */
enum class ReplyLanguage(val code: String, val label: String) {
    AUTO("auto", "Auto (match me) / আমার মতো"),
    BANGLA("bn", "বাংলা (Bangla)"),
    ENGLISH("en", "English"),
    MIXED("mix", "Banglish mix / মিশ্র");

    companion object {
        fun from(code: String?) = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/** Where Marin's voice comes from. */
enum class VoiceEngine(val code: String) {
    PHONE("phone"),
    AZURE("azure");

    companion object {
        fun from(code: String?) = entries.firstOrNull { it.code == code } ?: PHONE
    }
}

data class MyVoice(val id: String, val name: String, val time: Long)

data class ModelChoice(val id: String, val label: String, val cost: String)

/** Small settings store backed by private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("marin_prefs", Context.MODE_PRIVATE)

    private fun str(key: String, def: String = "") = sp.getString(key, def) ?: def
    private fun put(key: String, v: String) = sp.edit().putString(key, v.trim()).apply()

    init {
        // v2: the cheapest model (Haiku) became the default, as the user asked.
        if (sp.getInt("schema", 1) < 2) {
            sp.edit().putString("model", DEFAULT_MODEL).putInt("schema", 2).apply()
        }
    }

    var apiKey: String
        get() = str("api_key")
        set(v) = put("api_key", cleanKey(v))

    var userName: String
        get() = str("user_name")
        set(v) = put("user_name", v)

    var replyLanguage: ReplyLanguage
        get() = ReplyLanguage.from(sp.getString("reply_lang", "auto"))
        set(v) = put("reply_lang", v.code)

    /** Language the microphone listens for: "bn-BD" or "en-US". */
    var micLanguage: String
        get() = str("mic_lang", "bn-BD")
        set(v) = put("mic_lang", v)

    /** After Marin finishes speaking, listen again (hands-free talk). */
    var autoListen: Boolean
        get() = sp.getBoolean("auto_listen", true)
        set(v) = sp.edit().putBoolean("auto_listen", v).apply()

    /** While she talks, start listening as soon as you speak over her. */
    var bargeIn: Boolean
        get() = sp.getBoolean("barge_in", true)
        set(v) = sp.edit().putBoolean("barge_in", v).apply()

    /** How easily talking over her stops her (0 = hard … 1 = very easy). */
    var bargeSensitivity: Float
        get() = sp.getFloat("barge_sensitivity", 0.5f)
        set(v) = sp.edit().putFloat("barge_sensitivity", v).apply()

    /** Only a voice close to the phone counts as you (TV / other people are ignored). */
    var nearVoiceOnly: Boolean
        get() = sp.getBoolean("near_voice_only", true)
        set(v) = sp.edit().putBoolean("near_voice_only", v).apply()

    /** How loud the user's voice usually is at the mic, dBFS (NaN = not learned yet). */
    var voiceLevelDb: Float
        get() = sp.getFloat("voice_level_db", Float.NaN)
        set(v) = sp.edit().putFloat("voice_level_db", v).apply()

    /** How visible the on-screen buttons are (0.15 … 1). */
    var controlsAlpha: Float
        get() = sp.getFloat("controls_alpha", 1f)
        set(v) = sp.edit().putFloat("controls_alpha", v).apply()

    var controlsHidden: Boolean
        get() = sp.getBoolean("controls_hidden", false)
        set(v) = sp.edit().putBoolean("controls_hidden", v).apply()

    /** Settings were opened with the owner's password on this phone. */
    var settingsUnlocked: Boolean
        get() = sp.getBoolean("settings_unlocked", false)
        set(v) = sp.edit().putBoolean("settings_unlocked", v).apply()

    /** Use Google's voice-typing window instead of the in-app listener. */
    var dialogMic: Boolean
        get() = sp.getBoolean("dialog_mic", false)
        set(v) = sp.edit().putBoolean("dialog_mic", v).apply()

    var showSubtitles: Boolean
        get() = sp.getBoolean("subtitles", false)
        set(v) = sp.edit().putBoolean("subtitles", v).apply()

    var pitch: Float
        get() = sp.getFloat("pitch", 1.12f)
        set(v) = sp.edit().putFloat("pitch", v).apply()

    var speechRate: Float
        get() = sp.getFloat("rate", 1.0f)
        set(v) = sp.edit().putFloat("rate", v).apply()

    var voiceEngine: VoiceEngine
        get() = VoiceEngine.from(sp.getString("voice_engine", "phone"))
        set(v) = put("voice_engine", v.code)

    /** Phone TTS voice names ("" = choose automatically). */
    var banglaVoice: String
        get() = str("bn_voice")
        set(v) = put("bn_voice", v)

    var englishVoice: String
        get() = str("en_voice")
        set(v) = put("en_voice", v)

    var azureKey: String
        get() = str("azure_key")
        set(v) = put("azure_key", v)

    var azureRegion: String
        get() = str("azure_region", "southeastasia")
        set(v) = put("azure_region", v.lowercase())

    var elevenKey: String
        get() = str("eleven_key")
        set(v) = put("eleven_key", v)

    /** Voices the user made from their own recordings. */
    var myVoices: List<MyVoice>
        get() = try {
            val arr = org.json.JSONArray(str("my_voices", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                MyVoice(o.getString("id"), o.optString("name"), o.optLong("time"))
            }
        } catch (e: Exception) {
            emptyList()
        }
        set(v) {
            val arr = org.json.JSONArray()
            v.forEach { arr.put(org.json.JSONObject().put("id", it.id).put("name", it.name).put("time", it.time)) }
            sp.edit().putString("my_voices", arr.toString()).apply()
        }

    /** Where her voice comes from: "auto" (best available), "phone" (unlimited), "azure", "server" or "cartesia". */
    var voiceSource: String
        get() = str("voice_source", "auto")
        set(v) = put("voice_source", v)

    /** The user's own Gemini voice server (…/api/v1). */
    var voiceServerUrl: String
        get() = str("voice_server")
        set(v) = put("voice_server", v)

    fun serverVoice(characterId: String, default: String): String = str("server_voice_$characterId", default)

    fun setServerVoice(characterId: String, v: String) = put("server_voice_$characterId", v)

    /** Use another service that speaks the Claude API instead of an Anthropic key. */
    var useGateway: Boolean
        get() = sp.getBoolean("use_gateway", false)
        set(v) = sp.edit().putBoolean("use_gateway", v).apply()

    var gatewayUrl: String
        get() = str("gateway_url")
        set(v) = put("gateway_url", v)

    var gatewayKey: String
        get() = str("gateway_key")
        set(v) = put("gateway_key", v.replace(Regex("\\s+"), "").trim('"', '\''))

    /** true = "Authorization: Bearer <key>", false = "x-api-key: <key>". */
    var gatewayBearer: Boolean
        get() = sp.getBoolean("gateway_bearer", false)
        set(v) = sp.edit().putBoolean("gateway_bearer", v).apply()

    /** Model name on the gateway ("" = the model chosen above). */
    var gatewayModel: String
        get() = str("gateway_model")
        set(v) = put("gateway_model", v)

    /** Cartesia API key (sk_car_…). */
    var cartesiaKey: String
        get() = str("cartesia_key")
        set(v) = put("cartesia_key", v.replace(Regex("\\s+"), "").trim('"', '\''))

    /** Cartesia voice id a character speaks with ("" = not chosen yet). */
    fun cartesiaVoice(characterId: String): String = str("cartesia_voice_$characterId")

    fun setCartesiaVoice(characterId: String, v: String) = put("cartesia_voice_$characterId", v)

    /** Display name of the chosen Cartesia voice. */
    fun cartesiaVoiceName(characterId: String): String = str("cartesia_voice_name_$characterId")

    fun setCartesiaVoiceName(characterId: String, v: String) = put("cartesia_voice_name_$characterId", v)

    var matchStrength: Float
        get() = sp.getFloat("match_strength", 0.85f)
        set(v) = sp.edit().putFloat("match_strength", v).apply()

    /** The user's own voice a character speaks with ("" = Azure / phone voice). */
    fun customVoice(characterId: String): String = str("custom_voice_$characterId")

    fun setCustomVoice(characterId: String, voiceId: String) = put("custom_voice_$characterId", voiceId)

    /** Which character is on screen. */
    var character: String
        get() = str("character", "marin")
        set(v) = put("character", v)

    /** Azure voices are chosen per character (Marin keeps her earlier choice). */
    fun azureBangla(characterId: String, default: String): String =
        str(if (characterId == "marin") "azure_bn" else "azure_bn_$characterId", default)

    fun setAzureBangla(characterId: String, v: String) =
        put(if (characterId == "marin") "azure_bn" else "azure_bn_$characterId", v)

    fun azureEnglish(characterId: String, default: String): String =
        str(if (characterId == "marin") "azure_en" else "azure_en_$characterId", default)

    fun setAzureEnglish(characterId: String, v: String) =
        put(if (characterId == "marin") "azure_en" else "azure_en_$characterId", v)

    var model: String
        get() = str("model", DEFAULT_MODEL)
        set(v) = put("model", v)

    /** The day the user first met Marin (epoch millis). */
    val firstMetAt: Long
        get() {
            val saved = sp.getLong("first_met", 0L)
            if (saved != 0L) return saved
            val now = System.currentTimeMillis()
            sp.edit().putLong("first_met", now).apply()
            return now
        }

    companion object {
        const val DEFAULT_MODEL = "claude-haiku-5-5"

        private val KEY_PATTERN = Regex("sk-ant-[A-Za-z0-9_-]+")

        /**
         * Pulls the key out of whatever was pasted (for example the whole cURL
         * command from the Console) and drops spaces / line breaks.
         */
        fun cleanKey(raw: String): String {
            val joined = raw.replace(Regex("[\\s\\u200B-\\u200D\\uFEFF]+"), "")
            return KEY_PATTERN.find(joined)?.value ?: joined.trim('"', '\'', '`')
        }

        val MODELS = listOf(
            ModelChoice("claude-haiku-5-5", "Claude Haiku 5.5 — cheapest (recommended)", "≈ 10,000+ replies per \$5"),
            ModelChoice("claude-sonnet-5-5", "Claude Sonnet 5.5 — balanced", "≈ 600–1,000 replies per \$5"),
            ModelChoice("claude-opus-5-5", "Claude Opus 5.5 — smartest", "≈ 300–600 replies per \$5"),
        )

        /** Microsoft Azure neural voices (name to label). */
        val AZURE_BANGLA = listOf(
            "bn-BD-NabanitaNeural" to "Nabanita — Bangladesh (sweet, natural)",
            "bn-IN-TanishaaNeural" to "Tanishaa — Kolkata",
        )
        val AZURE_ENGLISH = listOf(
            "en-US-AvaNeural" to "Ava — warm, friendly",
            "en-US-JennyNeural" to "Jenny — cheerful",
            "en-US-AriaNeural" to "Aria — bright",
            "en-US-EmmaNeural" to "Emma — soft",
            "en-IN-NeerjaNeural" to "Neerja — Indian English",
        )
    }
}
