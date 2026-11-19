package com.marin.talkingai.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val fromUser: Boolean,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val isError: Boolean = false,
)

data class Memory(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val time: Long = System.currentTimeMillis(),
    /** true when the user taught it directly, false when Marin noticed it herself. */
    val taughtByUser: Boolean = false,
)

/**
 * Saves the whole chat history and Marin's long-term memories as JSON files in
 * the app's private storage, so they survive app restarts and updates.
 */
class ChatStore(context: Context) {
    private val chatFile = File(context.filesDir, "chat_history.json")
    private val memoryFile = File(context.filesDir, "memories.json")

    fun loadMessages(): List<ChatMessage> = readArray(chatFile).map {
        ChatMessage(
            id = it.optString("id"),
            fromUser = it.optBoolean("user"),
            text = it.optString("text"),
            time = it.optLong("time"),
        )
    }

    fun saveMessages(list: List<ChatMessage>) {
        val arr = JSONArray()
        list.filter { !it.isError }.forEach {
            arr.put(JSONObject().put("id", it.id).put("user", it.fromUser).put("text", it.text).put("time", it.time))
        }
        writeAtomic(chatFile, arr.toString())
    }

    fun loadMemories(): List<Memory> = readArray(memoryFile).map {
        Memory(
            id = it.optString("id"),
            text = it.optString("text"),
            time = it.optLong("time"),
            taughtByUser = it.optBoolean("taught"),
        )
    }

    fun saveMemories(list: List<Memory>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("text", it.text).put("time", it.time).put("taught", it.taughtByUser))
        }
        writeAtomic(memoryFile, arr.toString())
    }

    private fun readArray(f: File): List<JSONObject> = try {
        if (!f.exists()) emptyList() else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { arr.getJSONObject(it) }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.writeText(text)
            tmp.delete()
        }
    }
}
