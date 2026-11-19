package com.marin.talkingai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Where things are on one expression pose picture (see tools/make_poses.py). */
internal data class PoseSpec(
    val id: String,
    val image: Int,
    val w: Float,
    val h: Float,
    val faceX: Float,
    val faceY: Float,
    val mouthScale: Float = 1f,
    val blink: Int = 0,
    val blinkX: Float = 0f,
    val blinkY: Float = 0f,
    val clean: Int = 0,
    val cleanX: Float = 0f,
    val cleanY: Float = 0f,
    val mouthX: Float = 0f,
    val mouthY: Float = 0f,
    val mouthRot: Float = 0f,
    val squash: Boolean = false,
    val mouthTop: Float = 0f,
    val cut: Int = 0,
    val cutX: Float = 0f,
    val cutY: Float = 0f,
)

internal class PoseArt(
    val spec: PoseSpec,
    val image: ImageBitmap,
    val blink: ImageBitmap?,
    val clean: ImageBitmap?,
    val cut: ImageBitmap?,
)

/** Loads pose pictures in the background and keeps only a few in memory. */
internal class PoseBank(private val context: Context) {
    private val specs = POSES.associateBy { it.id }
    private val loaded = ConcurrentHashMap<String, PoseArt>()
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val order = ArrayDeque<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun has(id: String) = id == BASE || loaded.containsKey(id)

    fun get(id: String): PoseArt? = loaded[id]

    fun request(id: String) {
        if (id == BASE || loaded.containsKey(id) || !specs.containsKey(id) || !loading.add(id)) return
        scope.launch {
            try {
                val art = load(specs.getValue(id))
                synchronized(order) {
                    loaded[id] = art
                    order.remove(id)
                    order.addLast(id)
                    while (order.size > MAX_LOADED) loaded.remove(order.removeFirst())
                }
            } catch (e: Throwable) {
                com.marin.talkingai.data.CrashLog.record(context, "Could not load pose $id", e)
            } finally {
                loading.remove(id)
            }
        }
    }

    fun touch(id: String) {
        if (id == BASE) return
        synchronized(order) {
            if (order.remove(id)) order.addLast(id)
        }
    }

    private fun load(s: PoseSpec): PoseArt {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        fun bmp(id: Int) = if (id == 0) null else BitmapFactory.decodeResource(context.resources, id, opts)?.asImageBitmap()
        return PoseArt(s, bmp(s.image)!!, bmp(s.blink), bmp(s.clean), bmp(s.cut))
    }

    companion object {
        const val BASE = "base"
        private const val MAX_LOADED = 5
    }
}

/**
 * Chooses which picture of Marin to show: it follows her mood and what she is
 * doing, varies the pose during long replies, and cross-fades between them.
 */
internal class PoseDirector {
    var current = PoseBank.BASE
        private set
    var previous: String? = null
        private set
    var fade = 1f
        private set
    /** Set to true for one frame when a new pose starts (for a little hop). */
    var justSwitched = false
        private set

    private var lastMood = ""
    private var lastPhase = Phase.IDLE
    private var since = 0f
    private var index = 0
    private var pending: String? = null
    private var glanceUntil = 0f
    private var nextGlance = 22f
    private val rnd = Random(11)

    fun update(t: Float, dt: Float, phase: Phase, mood: String, bank: PoseBank) {
        justSwitched = false
        fade = (fade + dt / FADE_SECONDS).coerceAtMost(1f)
        if (fade >= 1f) previous = null

        val list = choices(phase, mood)
        list.forEach { bank.request(it) } // warm up the pictures we may need soon

        val changed = mood != lastMood || phase != lastPhase
        if (changed) {
            lastMood = mood
            lastPhase = phase
            index = rnd.nextInt(list.size)
            switchTo(list[index], t, bank)
        } else if (phase == Phase.SPEAKING && list.size > 1 && t - since > 6.5f) {
            // Long reply in the same mood: change pose now and then, like natural gestures.
            index++
            switchTo(list[index % list.size], t, bank)
        } else if (phase == Phase.IDLE) {
            if (t > nextGlance && current == PoseBank.BASE) {
                // Every so often she glances away or smiles to herself.
                val g = if (rnd.nextBoolean()) "a4" else "a2"
                glanceUntil = t + 2.2f + rnd.nextFloat() * 1.5f
                nextGlance = t + 18f + rnd.nextFloat() * 20f
                switchTo(g, t, bank)
            } else if (current != PoseBank.BASE && t > glanceUntil && t - since > 3f) {
                switchTo(PoseBank.BASE, t, bank)
            }
        }
        pending?.let { if (bank.has(it)) switchTo(it, t, bank) }
        bank.touch(current)
    }

    private fun switchTo(id: String, t: Float, bank: PoseBank) {
        if (id == current) {
            pending = null
            return
        }
        if (!bank.has(id)) {
            bank.request(id)
            pending = id
            return
        }
        pending = null
        previous = current
        current = id
        fade = 0f
        since = t
        justSwitched = true
    }

    private fun choices(phase: Phase, mood: String): List<String> = when (phase) {
        Phase.THINKING -> listOf("b5", "a3")
        Phase.LISTENING -> listOf(PoseBank.BASE, "a1")
        Phase.IDLE -> when (mood) {
            "sad" -> listOf("b1")
            "shy", "love" -> listOf("a2")
            else -> listOf(PoseBank.BASE)
        }
        Phase.SPEAKING -> MOOD_POSES[mood] ?: listOf(PoseBank.BASE, "a1")
    }

    companion object {
        private const val FADE_SECONDS = 0.32f
        private val MOOD_POSES = mapOf(
            "calm" to listOf(PoseBank.BASE, "a1"),
            "happy" to listOf("a2", PoseBank.BASE, "b2"),
            "laughing" to listOf("a5", "b2"),
            "excited" to listOf("b2", "a5"),
            "playful" to listOf("b4", "a5"),
            "shy" to listOf("b1", "a2"),
            "love" to listOf("a2", "b1"),
            "thinking" to listOf("b5", "a3"),
            "curious" to listOf("a3", "a1"),
            "surprised" to listOf("a1", "b3"),
            "embarrassed" to listOf("b3", "b1"),
            "sad" to listOf("b1"),
        )
    }
}
