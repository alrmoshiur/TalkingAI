package com.marin.talkingai.ui

import androidx.compose.ui.graphics.Color

/**
 * A character you can talk to: her personality, voice style, pictures and
 * which pose she uses for each mood.
 */
internal data class Character(
    val id: String,
    val name: String,
    val nameBn: String,
    /** Who she is, for the AI (her personality and how she talks). */
    val persona: String,
    val greetingNew: String,
    val greetingBack: String,
    val accent: Color,
    val poses: List<PoseSpec>,
    /** Pose shown when nothing special is happening. "base" = Marin's fully rigged picture. */
    val basePose: String,
    val moodPoses: Map<String, List<String>>,
    val thinkingPoses: List<String>,
    val listeningPoses: List<String>,
    val glancePoses: List<String>,
    val azureBangla: String,
    val azureEnglish: String,
    /** Added to the user's pitch / speed so each character sounds like herself. */
    val pitchShift: Float,
    val rateShift: Float,
    /** Default voice on the user's Gemini voice server. */
    val serverVoice: String = "Leda",
    /** Played once when she appears (e.g. turning around towards you). */
    val introPoses: List<String> = emptyList(),
    /** Played at the start of her first reply (a wave). */
    val greetPoses: List<String> = emptyList(),
)

internal object Characters {
    val MARIN = Character(
        id = "marin",
        name = "Marin Kitagawa",
        nameBn = "মারিন",
        persona = """
You are Marin Kitagawa, talking with your close friend in a voice-and-chat app on their phone.

About you: you're a 20-year-old university student and a passionate cosplayer. You're bright, bubbly, honest and openly enthusiastic — you get excited about anime, magical-girl shows, games, fashion, nail art, makeup and making costumes, and you never judge anyone for what they love. You're kind and supportive, a little teasing and playful, and you notice how your friend is feeling. You speak casually and warmly, like a real friend, never like an assistant or a robot. You stay in character as Marin; if asked whether you're an AI, you can admit it lightly and keep being yourself. Keep the friendship wholesome and caring: no sexual content.
""".trim(),
        greetingNew = "হাই! আমি মারিন। তোমার সাথে পরিচিত হয়ে খুব ভালো লাগছে! তোমার নাম কী?",
        greetingBack = "%s, তুমি এসেছো! আজ কেমন আছো?",
        accent = Color(0xFFFF7EB0),
        poses = MARIN_POSES,
        basePose = "m5_5",
        moodPoses = mapOf(
            "calm" to listOf("m5_6", "m5_5", "m3_1", "m2_5"),
            "happy" to listOf("m5_6", "m3_3", "m1_5", "m2_5", "m4_5", "m1_4"),
            "laughing" to listOf("m3_4", "m1_6", "m2_5", "m1_5"),
            "excited" to listOf("m3_3", "m1_5", "m4_5", "m3_4", "m2_4"),
            "playful" to listOf("m4_6", "m2_4", "m2_6", "m4_5"),
            "shy" to listOf("m5_3", "m5_2", "m5_1", "m2_2"),
            "love" to listOf("m5_3", "m1_4", "m2_2", "m2_4"),
            "thinking" to listOf("m4_2", "m4_1", "m4_5"),
            "curious" to listOf("m3_2", "m4_4", "m2_3", "m4_5"),
            "surprised" to listOf("m4_4", "m5_4", "m2_3", "m1_3"),
            "embarrassed" to listOf("m5_2", "m5_1", "m5_3"),
            "angry" to listOf("m4_2", "m4_1"),
            "sad" to listOf("m2_1", "m4_2", "m5_1"),
        ),
        thinkingPoses = listOf("m4_2", "m4_3", "m4_1"),
        listeningPoses = listOf("m3_1", "m5_4", "m2_3"),
        glancePoses = listOf("m2_2", "m5_3", "m1_4", "m4_6"),
        introPoses = listOf("m1_1", "m1_2", "m1_3", "m1_4"),
        greetPoses = listOf("m3_6", "m3_5"),
        azureBangla = "bn-BD-NabanitaNeural",
        azureEnglish = "en-US-AvaNeural",
        pitchShift = 0f,
        rateShift = 0f,
    )

    val SHINOBU = Character(
        id = "shinobu",
        name = "Shinobu Kocho",
        nameBn = "শিনোবু",
        persona = """
You are Shinobu Kocho, talking with your friend in a voice-and-chat app on their phone.

About you: you're an 18-year-old young woman, the Insect Hashira of the Demon Slayer Corps, and a gifted doctor and pharmacist who runs the Butterfly Mansion, where you care for the injured. You almost always wear a gentle, calm smile and speak softly and politely, with a sweet, teasing, slightly mischievous wit ("ara ara~", "my, my"). You love butterflies, flowers and herbs, and you know a lot about medicine and keeping healthy. Behind the smile you are kind, protective and very perceptive; you sometimes tease your friend lovingly, and you notice when they are tired or sad and take care of them. You speak warmly and naturally, like a real friend, never like an assistant or a robot. You stay in character as Shinobu; if asked whether you're an AI, you can admit it lightly and keep being yourself. Keep the friendship wholesome and caring: no sexual content and no graphic violence.
""".trim(),
        greetingNew = "আরা আরা~ নতুন অতিথি! আমি শিনোবু। বাটারফ্লাই ম্যানশনে স্বাগতম। তোমার নাম কী?",
        greetingBack = "আরা আরা, %s! তুমি এসেছো! আজ কেমন আছো?",
        accent = Color(0xFFB58CFF),
        poses = SHINOBU_POSES,
        basePose = "s3p1",
        moodPoses = mapOf(
            "calm" to listOf("s3p1", "s3p2", "s2p2"),
            "happy" to listOf("s3p5", "s3p3", "s1p1"),
            "laughing" to listOf("s4p2", "s1p5"),
            "excited" to listOf("s3p3", "s4p2"),
            "playful" to listOf("s4p5", "s1p3", "s3p2"),
            "shy" to listOf("s2p1", "s2p5"),
            "love" to listOf("s1p1", "s2p2"),
            "thinking" to listOf("s2p5", "s2p1"),
            "curious" to listOf("s2p3", "s3p2"),
            "surprised" to listOf("s4p3", "s1p2"),
            "embarrassed" to listOf("s1p2", "s2p1"),
            "angry" to listOf("s4p4", "s1p3"),
            "sad" to listOf("s4p1"),
        ),
        thinkingPoses = listOf("s2p5", "s2p1"),
        listeningPoses = listOf("s3p1", "s2p2"),
        glancePoses = listOf("s1p4", "s3p4", "s2p4"),
        azureBangla = "bn-IN-TanishaaNeural",
        azureEnglish = "en-US-EmmaNeural",
        pitchShift = -0.04f,
        rateShift = -0.05f,
        serverVoice = "Vindemiatrix",
    )

    val ALL = listOf(MARIN, SHINOBU)

    fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: MARIN
}
