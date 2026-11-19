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

/** Small settings store backed by private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("marin_prefs", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) = sp.edit().putString("api_key", v.trim()).apply()

    var userName: String
        get() = sp.getString("user_name", "") ?: ""
        set(v) = sp.edit().putString("user_name", v.trim()).apply()

    var replyLanguage: ReplyLanguage
        get() = ReplyLanguage.from(sp.getString("reply_lang", "auto"))
        set(v) = sp.edit().putString("reply_lang", v.code).apply()

    /** Language the microphone listens for: "bn-BD" or "en-US". */
    var micLanguage: String
        get() = sp.getString("mic_lang", "bn-BD") ?: "bn-BD"
        set(v) = sp.edit().putString("mic_lang", v).apply()

    var voiceEnabled: Boolean
        get() = sp.getBoolean("voice_on", true)
        set(v) = sp.edit().putBoolean("voice_on", v).apply()

    /** After Marin finishes speaking, open the mic again (hands-free talk). */
    var autoListen: Boolean
        get() = sp.getBoolean("auto_listen", false)
        set(v) = sp.edit().putBoolean("auto_listen", v).apply()

    var pitch: Float
        get() = sp.getFloat("pitch", 1.15f)
        set(v) = sp.edit().putFloat("pitch", v).apply()

    var speechRate: Float
        get() = sp.getFloat("rate", 0.95f)
        set(v) = sp.edit().putFloat("rate", v).apply()

    /** Selected TTS voice names ("" = choose automatically). */
    var banglaVoice: String
        get() = sp.getString("bn_voice", "") ?: ""
        set(v) = sp.edit().putString("bn_voice", v).apply()

    var englishVoice: String
        get() = sp.getString("en_voice", "") ?: ""
        set(v) = sp.edit().putString("en_voice", v).apply()

    var model: String
        get() = sp.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = sp.edit().putString("model", v).apply()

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
        const val DEFAULT_MODEL = "claude-opus-5-5"
        val MODELS = listOf(
            "claude-opus-5-5" to "Claude Opus 5.5 (best, default)",
            "claude-sonnet-5-5" to "Claude Sonnet 5.5 (faster, cheaper)",
            "claude-haiku-5-5" to "Claude Haiku 5.5 (cheapest)",
        )
    }
}
