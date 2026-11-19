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
            client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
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
    ): MarinReply {
        if (apiKey.isBlank()) throw MarinException("API key নেই। Settings-এ গিয়ে Claude API key দিন।\nNo API key yet — add it in Settings.")

        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            // Stable instructions + memories first, so they can be served from the prompt cache.
            .system(systemPrompt(memories, userName, language))
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            // If a safety check declines a reply, let the server retry on a fallback model.
            .addBeta("server-side-fallback-2026-07-01")
            .fallbacksDefault()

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

        val response = try {
            clientFor(apiKey).beta().messages().create(builder.build())
        } catch (e: UnauthorizedException) {
            throw MarinException("API key কাজ করছে না। Settings-এ সঠিক key দিন।\nThe API key was rejected — please check it in Settings.")
        } catch (e: PermissionDeniedException) {
            throw MarinException("এই API key দিয়ে অনুমতি নেই।\nThis API key doesn't have permission for this model.")
        } catch (e: NotFoundException) {
            throw MarinException("Model পাওয়া যায়নি ($model)। Settings থেকে অন্য model বেছে নিন।\nModel not found — pick another one in Settings.")
        } catch (e: RateLimitException) {
            throw MarinException("একটু বেশি দ্রুত কথা হচ্ছে! কিছুক্ষণ পর আবার চেষ্টা করুন।\nToo many requests — please wait a moment and try again.")
        } catch (e: OverloadedException) {
            throw MarinException("সার্ভার এখন ব্যস্ত, একটু পর আবার চেষ্টা করুন।\nThe server is busy — try again in a little while.")
        } catch (e: BadRequestException) {
            val msg = e.apiMessage().orElse(e.message ?: "")
            if (msg.contains("credit", ignoreCase = true)) {
                throw MarinException("Anthropic account-এ credit শেষ। console.anthropic.com-এ credit যোগ করুন।\nYour Anthropic account is out of credit.")
            }
            throw MarinException("Request error: $msg")
        } catch (e: AnthropicServiceException) {
            throw MarinException("সার্ভারে সমস্যা (${e.statusCode()})। আবার চেষ্টা করুন।\nServer error — please try again.")
        } catch (e: AnthropicIoException) {
            throw MarinException("ইন্টারনেট সংযোগ নেই বা দুর্বল।\nCan't reach the internet — check your connection.")
        }

        if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) {
            return MarinReply("উম্… এটা নিয়ে আমি কথা বলতে পারব না। চলো অন্য কিছু নিয়ে গল্প করি! Hmm, I can't talk about that one — let's chat about something else!", "shy", emptyList())
        }

        val raw = response.content()
            .mapNotNull { block -> block.text().orElse(null)?.text() }
            .joinToString("\n")
            .trim()
        return parse(raw)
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
- Respond to everything your friend actually said — every question and every feeling — then keep the conversation going naturally, often with a question back.
- If they want to learn something or need real help (study, advice, ideas), help properly and clearly, still in your own cheerful voice; it's fine to go a bit longer then.
- Use what you remember about them naturally, the way a friend would ("How did that exam go?"), without listing facts back at them.
- Language: $languageRule

Your face:
Start every reply with a mood tag that matches how you feel while saying it, exactly like [[mood: happy]]. Choose one of: happy, excited, playful, shy, love, calm, thinking, surprised, sad. Your face and voice on screen follow it.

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
        private const val MAX_HISTORY = 60
        private const val MIN_HISTORY = 30
        private const val HISTORY_STEP = 30
        val MOODS = setOf("happy", "excited", "playful", "shy", "love", "calm", "thinking", "surprised", "sad")
        private val MOOD_TAG = Regex("""\[\[\s*mood\s*:\s*([a-zA-Z]+)\s*]]""", RegexOption.IGNORE_CASE)
        private const val MAX_MEMORIES = 300
        private val MEMORY_TAG = Regex("""\[\[\s*remember\s*:\s*(.+?)\s*]]""", RegexOption.IGNORE_CASE)
    }
}
