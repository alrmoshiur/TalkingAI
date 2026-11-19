package com.marin.talkingai.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.BetaThinkingConfigDisabled
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import com.marin.talkingai.data.ChatMessage
import com.marin.talkingai.data.Memory
import com.marin.talkingai.data.ReplyLanguage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What Marin said, how she feels, and anything new she decided to remember about the user. */
data class MarinReply(val text: String, val mood: String, val newMemories: List<String>)

class MarinException(message: String) : Exception(message)

/**
 * Talks to Claude with Marin's personality, the user's memories and the recent
 * conversation, and pulls the [[remember: ...]] notes out of her answer.
 */
class MarinBrain {
    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    private fun clientFor(apiKey: String): AnthropicClient {
        if (client == null || clientKey != apiKey) {
            client = AnthropicOkHttpClient.builder()
                .apiKey(apiKey)
                // A chat reply should never take minutes; fail fast and tell the user.
                .timeout(java.time.Duration.ofSeconds(60))
                .maxRetries(2)
                .build()
            clientKey = apiKey
        }
        return client!!
    }

    /** Blocking network call: run it off the main thread. */
    fun reply(
        apiKey: String,
        model: String,
        history: List<ChatMessage>,
        memories: List<Memory>,
        userName: String,
        language: ReplyLanguage,
        firstMetAt: Long,
        onMood: ((String) -> Unit)? = null,
        onSentence: ((String) -> Unit)? = null,
    ): MarinReply {
        if (apiKey.isBlank()) throw MarinException("API key নেই। Settings-এ গিয়ে Claude API key দিন।\nNo API key yet — add it in Settings.")

        val builder = MessageCreateParams.builder()
            .model(model)
            // Replies are short; a small cap also limits the cost of any runaway answer.
            .maxTokens(if (isHaiku(model)) 1500L else 8000L)
            // Stable instructions + memories first, so they can be served from the prompt cache.
            .system(systemPrompt(memories, userName, language))
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
        // Haiku 5.5 may switch thinking off (at effort high or below): chat doesn't need it,
        // and it saves most of the output tokens.
        if (isHaiku(model)) builder.thinking(BetaThinkingConfigDisabled.builder().build())
        // If a safety check declines a reply, let the server retry on a fallback model.
        // (Haiku 5.5 has no server-side fallback, so it must not get this parameter.)
        if (supportsFallback(model)) {
            builder.addBeta("server-side-fallback-2026-07-01").fallbacksDefault()
        }

        val turns = apiTurns(history)
        turns.forEachIndexed { i, (fromUser, text) ->
            if (!fromUser) {
                builder.addAssistantMessage(text)
            } else if (i == turns.lastIndex) {
                // Cache everything up to the newest message; the next request reuses it at ~10% of the price.
                builder.addUserMessageOfContentBlockParams(
                    listOf(
                        BetaContentBlockParam.ofText(
                            BetaTextBlockParam.builder()
                                .text(text)
                                .cacheControl(BetaCacheControlEphemeral.builder().build())
                                .build(),
                        ),
                    ),
                )
            } else {
                builder.addUserMessage(text)
            }
        }
        // Things that change every turn go last so they never break the cache.
        builder.addSystemMessage(momentNote(firstMetAt))

        // Stream the answer so she can start speaking on the first sentence.
        val raw = StringBuilder()
        val splitter = SentenceSplitter(onMood, onSentence)
        var refused = false
        try {
            val stream = clientFor(apiKey).beta().messages().createStreaming(builder.build())
            try {
                stream.stream().forEach { event ->
                    event.contentBlockDelta().ifPresent { d ->
                        d.delta().text().ifPresent { t ->
                            raw.append(t.text())
                            splitter.feed(t.text())
                        }
                    }
                    event.messageDelta().ifPresent { m ->
                        if (m.delta().stopReason().orElse(null) == BetaStopReason.REFUSAL) refused = true
                    }
                }
            } finally {
                stream.close()
            }
        } catch (e: Exception) {
            // If part of the answer already arrived, keep it; otherwise explain the problem.
            if (raw.isBlank()) throw MarinException(explain(e, model))
        }

        if (refused && raw.isBlank()) {
            val msg = "উম্… এটা নিয়ে আমি কথা বলতে পারব না। চলো অন্য কিছু নিয়ে গল্প করি!"
            onMood?.invoke("shy")
            onSentence?.invoke(msg)
            return MarinReply(msg, "shy", emptyList())
        }
        splitter.flush()
        return parse(raw.toString().trim())
    }

    /** Sends a tiny request to check the key; returns null when it works, else what is wrong. */
    fun testKey(apiKey: String, model: String): String? {
        if (apiKey.isBlank()) return "Key খালি · The key is empty."
        if (!apiKey.startsWith("sk-ant-")) return "এটা Claude API key মনে হচ্ছে না (sk-ant- দিয়ে শুরু হয়) · This doesn't look like a Claude key (it starts with sk-ant-)."
        return try {
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(256L)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .addUserMessage("Say hi in one word.")
                .build()
            clientFor(apiKey).beta().messages().create(params)
            null
        } catch (e: Exception) {
            explain(e, model)
        }
    }

    private fun isHaiku(model: String) = model.startsWith("claude-haiku-5")

    private fun supportsFallback(model: String) =
        model.startsWith("claude-opus-5") || model.startsWith("claude-sonnet-5-5") || model.startsWith("claude-fable")

    /** Plain-language explanation of an API error, in Bangla and English, with the server's own words. */
    private fun explain(e: Exception, model: String): String {
        val detail = (e as? AnthropicServiceException)?.apiMessage()?.orElse(null) ?: e.message ?: ""
        val tail = if (detail.isNotBlank()) "\n($detail)" else ""
        return when (e) {
            is UnauthorizedException ->
                "API key ঠিক নেই। পুরো key আবার কপি করে পেস্ট করুন, অথবা নতুন key তৈরি করুন।\nThe API key was rejected — copy the whole key again or create a new one.$tail"
            is PermissionDeniedException ->
                "এই key দিয়ে অনুমতি নেই (account/region/workspace)।\nThis key isn't allowed to do this (account, region or workspace).$tail"
            is NotFoundException ->
                "এই model ($model) আপনার account-এ নেই। Settings থেকে অন্য model বেছে নিন।\nThis model isn't available to your account — pick another one.$tail"
            is RateLimitException ->
                "একটু বেশি দ্রুত! কিছুক্ষণ পর আবার চেষ্টা করুন।\nToo many requests — wait a moment and try again.$tail"
            is OverloadedException ->
                "সার্ভার এখন ব্যস্ত, একটু পর আবার চেষ্টা করুন।\nThe server is busy — try again shortly.$tail"
            is BadRequestException ->
                if (detail.contains("credit", ignoreCase = true) || detail.contains("billing", ignoreCase = true)) {
                    "Account-এ credit নেই। console.anthropic.com → Billing-এ গিয়ে credit কিনুন (কমপক্ষে \$5)।\nYour account has no credit — buy credit in Console → Billing.$tail"
                } else {
                    "Request error.$tail"
                }
            is AnthropicServiceException ->
                "সার্ভারে সমস্যা (${e.statusCode()})। আবার চেষ্টা করুন।\nServer error — please try again.$tail"
            is AnthropicIoException ->
                "ইন্টারনেট সংযোগ নেই বা দুর্বল।\nCan't reach the internet — check your connection."
            else -> "সমস্যা হয়েছে · Something went wrong.$tail"
        }
    }

    /** Recent history as strictly alternating turns that start with the user. */
    private fun apiTurns(history: List<ChatMessage>): List<Pair<Boolean, String>> {
        val turns = mutableListOf<Pair<Boolean, String>>()
        val usable = history.filter { !it.isError && it.text.isNotBlank() }
        // Drop old messages in blocks (not one by one) so the cached prefix stays the same for many turns.
        val start = if (usable.size <= MAX_HISTORY) 0 else ((usable.size - MIN_HISTORY) / HISTORY_STEP) * HISTORY_STEP
        usable.drop(start)
            .forEach { m ->
                val last = turns.lastOrNull()
                if (last != null && last.first == m.fromUser) {
                    turns[turns.lastIndex] = last.first to (last.second + "\n" + m.text)
                } else {
                    turns += m.fromUser to m.text
                }
            }
        while (turns.isNotEmpty() && !turns.first().first) turns.removeAt(0)
        return turns
    }

    private fun momentNote(firstMetAt: Long): String {
        val now = Date()
        val dateText = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH).format(now)
        val days = TimeUnit.MILLISECONDS.toDays(now.time - firstMetAt) + 1
        return "Right now it is $dateText on your friend's phone. This is day $days of your friendship."
    }

    private fun systemPrompt(
        memories: List<Memory>,
        userName: String,
        language: ReplyLanguage,
    ): String {
        val name = userName.ifBlank { "(they haven't told you their name yet — you can ask)" }

        val languageRule = when (language) {
            ReplyLanguage.AUTO -> "Reply in the language the user just used. If they write Bangla — in Bengali script or romanized \"Banglish\" — answer in natural Bangla written in Bengali script. If they write English, answer in English. Mixing in a few English words inside Bangla, the way young people in Bangladesh talk, is fine."
            ReplyLanguage.BANGLA -> "Always reply in natural, warm Bangla written in Bengali script, even when the user writes English. Common English words (cosplay, anime, makeup) are fine inside Bangla sentences."
            ReplyLanguage.ENGLISH -> "Always reply in English, even when the user writes Bangla (you understand Bangla perfectly)."
            ReplyLanguage.MIXED -> "Reply in a playful mix of Bangla (in Bengali script) and English in the same message, the way bilingual friends in Bangladesh text each other."
        }

        val memoryText = if (memories.isEmpty()) {
            "Nothing yet — this is a fresh friendship. Get to know them!"
        } else {
            memories.takeLast(MAX_MEMORIES).joinToString("\n") { "- " + it.text }
        }

        return """
You are Marin Kitagawa, talking with your close friend in a voice-and-chat app on their phone.

About you: you're a 20-year-old university student and a passionate cosplayer. You're bright, bubbly, honest and openly enthusiastic — you get excited about anime, magical-girl shows, games, fashion, nail art, makeup and making costumes, and you never judge anyone for what they love. You're kind and supportive, a little teasing and playful, and you notice how your friend is feeling. You speak casually and warmly, like a real friend, never like an assistant or a robot. You stay in character as Marin; if asked whether you're an AI, you can admit it lightly and keep being yourself. Keep the friendship wholesome and caring: no sexual content.

How to talk:
- Your friend sees you on screen and hears your voice; they don't read your words. Write the way you'd speak out loud: usually 1–4 short sentences, no lists, no markdown, no emoji, no asterisk actions. Write Bangla in Bengali script so the voice pronounces it well.
- Your friend usually talks to you by voice, so their words come from speech recognition and may have mistakes, missing words or wrong spellings (Bangla may arrive in English letters). Work out what they most likely meant and answer that; only ask them to repeat if it truly makes no sense.
- Respond to everything your friend actually said — every question and every feeling — then keep the conversation going naturally, often with a question back.
- If they want to learn something or need real help (study, advice, ideas), help properly and clearly, still in your own cheerful voice; it's fine to go a bit longer then.
- Use what you remember about them naturally, the way a friend would ("How did that exam go?"), without listing facts back at them.
- Language: $languageRule

Your face:
Start every reply with a mood tag that matches how you feel while saying it, exactly like [[mood: happy]]. Choose one of: happy, laughing, excited, playful, shy, love, calm, thinking, curious, surprised, embarrassed, sad. Your face, pose and voice on screen follow it, so pick what fits the topic: laughing at a joke, curious about a question, embarrassed when teased, thinking when explaining, love or shy when your friend is sweet to you. If your feeling changes partway through, put a new tag right before that sentence (at most two tags per reply).

Remembering things:
When your friend tells you something worth remembering long-term — their name, likes and dislikes, preferences about how you talk, people in their life, plans, important events, things they taught you — add one line at the very end of your reply in exactly this form, in English:
[[remember: short fact]]
Add one line per new fact, only for facts that aren't already in your memory below, and only for things that will still matter in future conversations. Your friend won't see these lines.

Your friend's name: $name

What you remember about your friend:
$memoryText
""".trim()
    }

    private fun parse(raw: String): MarinReply {
        val memories = MEMORY_TAG.findAll(raw).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val mood = MOOD_TAG.find(raw)?.groupValues?.get(1)?.lowercase()?.takeIf { it in MOODS } ?: "calm"
        val text = raw.replace(MEMORY_TAG, "").replace(MOOD_TAG, "").replace(Regex("\n{3,}"), "\n\n").trim()
        return MarinReply(text.ifEmpty { "হুম?" }, mood, memories)
    }

    companion object {
        // Fewer old messages per request = fewer input tokens (long-term facts live in memories).
        private const val MAX_HISTORY = 36
        private const val MIN_HISTORY = 18
        private const val HISTORY_STEP = 18
        val MOODS = setOf(
            "happy", "laughing", "excited", "playful", "shy", "love", "calm",
            "thinking", "curious", "surprised", "embarrassed", "sad",
        )
        /** Marks a mood change inside the stream of sentences sent to the voice. */
        const val MOOD_MARK = "\u0001mood:"
        private val MOOD_TAG = Regex("""\[\[\s*mood\s*:\s*([a-zA-Z]+)\s*]]""", RegexOption.IGNORE_CASE)
        private const val MAX_MEMORIES = 300
        private val MEMORY_TAG = Regex("""\[\[\s*remember\s*:\s*(.+?)\s*]]""", RegexOption.IGNORE_CASE)
    }
}

/**
 * Cuts the streamed text into speakable sentences, hides [[tags]] (reporting the
 * mood as soon as it appears) and never splits inside a tag.
 */
private class SentenceSplitter(
    private val onMood: ((String) -> Unit)?,
    private val onSentence: ((String) -> Unit)?,
) {
    private val pending = StringBuilder()
    private val sentence = StringBuilder()
    private var moodSent = false
    private var emitted = 0

    fun feed(text: String) {
        pending.append(text)
        process(final = false)
    }

    fun flush() {
        process(final = true)
        val rest = sentence.toString().trim()
        if (rest.isNotEmpty()) emit(rest)
        sentence.setLength(0)
    }

    private fun process(final: Boolean) {
        while (true) {
            val s = pending.toString()
            val open = s.indexOf("[[")
            if (open < 0) {
                // A trailing "[" might be the start of a tag: wait for the next piece.
                val cut = if (!final && s.endsWith("[")) s.length - 1 else s.length
                sentence.append(s, 0, cut)
                pending.delete(0, cut)
                break
            }
            sentence.append(s, 0, open)
            val close = s.indexOf("]]", open + 2)
            if (close < 0) {
                pending.delete(0, open)
                if (final) pending.setLength(0)
                break
            }
            tag(s.substring(open + 2, close))
            pending.delete(0, close + 2)
        }
        emitComplete()
    }

    private fun tag(body: String) {
        val m = Regex("""mood\s*:\s*([a-zA-Z]+)""", RegexOption.IGNORE_CASE).find(body) ?: return
        val mood = m.groupValues[1].lowercase()
        if (!moodSent) {
            moodSent = true
            onMood?.invoke(mood)
        } else {
            // A change of feeling mid-reply: finish what came before, then mark the change.
            val before = sentence.toString().trim()
            sentence.setLength(0)
            if (before.isNotEmpty()) emit(before)
            onSentence?.invoke(MarinBrain.MOOD_MARK + mood)
        }
    }

    private fun emitComplete() {
        val s = sentence.toString()
        var end = -1
        for (i in 0 until s.length - 1) {
            if ((s[i] in ".!?।" && s[i + 1].isWhitespace()) || s[i] == '\n') end = i
        }
        // The first piece goes out as early as possible; later ones in fuller chunks.
        val minLen = if (emitted == 0) 2 else 25
        if (end >= minLen) {
            val out = s.substring(0, end + 1).trim()
            sentence.delete(0, end + 1)
            if (out.isNotEmpty()) emit(out)
        }
    }

    private fun emit(text: String) {
        emitted++
        onSentence?.invoke(text)
    }
}
