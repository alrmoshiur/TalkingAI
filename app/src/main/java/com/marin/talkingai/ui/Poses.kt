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
    /** Width of her drawn smile (poses that keep their own mouth). */
    val mouthW: Float = 0f,
    val hasMouth: Boolean = false,
    /** Lower-lip sprite + the lip line, for the mesh mouth that really opens. */
    val lips: Int = 0,
    val lipsX: Float = 0f,
    val lipsY: Float = 0f,
    val lineY: FloatArray? = null,
    val smileL: Float = 0.1f,
    val smileR: Float = 0.9f,
)

internal class PoseArt(
    val spec: PoseSpec,
    val image: ImageBitmap,
    val blink: ImageBitmap?,
    val clean: ImageBitmap?,
    val cut: ImageBitmap?,
    val lips: ImageBitmap?,
    /** The head cut out with soft edges, so only the head tilts and nods. */
    val head: ImageBitmap?,
    val headX: Float,
    val headY: Float,
)

/** Loads pose pictures in the background and keeps only a few in memory. */
internal class PoseBank(private val context: Context, poses: List<PoseSpec>) {
    private val specs = poses.associateBy { it.id }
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
        val full = BitmapFactory.decodeResource(context.resources, s.image, opts)
        // Soft-edged head layer around the face.
        val cx = s.faceX
        val cy = s.faceY - s.w * 0.04f
        val rx = s.w * 0.36f
        val ry = s.w * 0.45f
        val x0 = (cx - rx).toInt().coerceIn(0, full.width - 1)
        val y0 = (cy - ry).toInt().coerceIn(0, full.height - 1)
        val x1 = (cx + rx).toInt().coerceIn(x0 + 1, full.width)
        val y1 = (cy + ry).toInt().coerceIn(y0 + 1, full.height)
        val hw = x1 - x0
        val hh = y1 - y0
        val px = IntArray(hw * hh)
        full.getPixels(px, 0, hw, x0, y0, hw, hh)
        for (j in 0 until hh) {
            val dy = (y0 + j - cy) / ry
            for (i in 0 until hw) {
                val dx = (x0 + i - cx) / rx
                val d = kotlin.math.sqrt(dx * dx + dy * dy)
                val a = ((1.0f - d) / 0.24f).coerceIn(0f, 1f)
                val sm = a * a * (3 - 2 * a)
                val k = j * hw + i
                px[k] = ((sm * 255).toInt() shl 24) or (px[k] and 0x00FFFFFF)
            }
        }
        val head = Bitmap.createBitmap(px, hw, hh, Bitmap.Config.ARGB_8888)
        return PoseArt(
            s, full.asImageBitmap(), bmp(s.blink), bmp(s.clean), bmp(s.cut), bmp(s.lips),
            head.asImageBitmap(), x0.toFloat(), y0.toFloat(),
        )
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
internal class PoseDirector(private val character: Character) {
    var current = character.basePose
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
            val home = list.first()
            if (t > nextGlance && current == home && character.glancePoses.isNotEmpty()) {
                // Every so often she glances away or smiles to herself.
                val g = character.glancePoses[rnd.nextInt(character.glancePoses.size)]
                glanceUntil = t + 2.2f + rnd.nextFloat() * 1.5f
                nextGlance = t + 18f + rnd.nextFloat() * 20f
                switchTo(g, t, bank)
            } else if (current != home && t > glanceUntil && t - since > 3f) {
                switchTo(home, t, bank)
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
        Phase.THINKING -> character.thinkingPoses
        Phase.LISTENING -> character.listeningPoses
        Phase.IDLE -> when (mood) {
            "sad" -> character.moodPoses["sad"] ?: listOf(character.basePose)
            "shy", "love" -> listOf(character.moodPoses[mood]?.first() ?: character.basePose)
            else -> listOf(character.basePose)
        }
        Phase.SPEAKING -> character.moodPoses[mood] ?: listOf(character.basePose)
    }

    companion object {
        private const val FADE_SECONDS = 0.32f
    }
}
