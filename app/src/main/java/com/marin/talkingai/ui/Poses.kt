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
    /** Point between her eyes. */
    val faceX: Float,
    val faceY: Float,
    val mouthScale: Float = 1f,
    /** Size of her face (eye distance) in this picture, so every pose shows her face equally big. */
    val unit: Float = 0f,
    /** False = this pose can't move its mouth (profile etc.), so it's never used while she talks. */
    val talk: Boolean = true,
    /** How far her own drawn mouth closes / opens while she talks (1 = as drawn). */
    val openMin: Float = 0.16f,
    val openMax: Float = 1f,
    /** Hair on a 13 × 21 grid (digits 0–9), so only the hair sways. */
    val hair: String? = null,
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
) {
    /** Face size used for layout (falls back to a guess from the picture width). */
    val faceUnit: Float get() = if (unit > 0f) unit else w * 0.3f
}

internal class PoseArt(
    val spec: PoseSpec,
    val image: ImageBitmap,
    /** Same picture for the mesh warp (hair sway, breathing, head motion). */
    val bitmap: Bitmap,
    val blink: ImageBitmap?,
    val clean: ImageBitmap?,
    val cut: ImageBitmap?,
    val lips: ImageBitmap?,
    /** The lips sprite for the mouth mesh. */
    val lipsBitmap: Bitmap?,
    /** Hair weight (0..1) at each mesh vertex. */
    val hair: FloatArray,
)

/** Loads pose pictures in the background and keeps only a few in memory. */
internal class PoseBank(private val context: Context, poses: List<PoseSpec>) {
    private val specs = poses.associateBy { it.id }
    private val loaded = ConcurrentHashMap<String, PoseArt>()
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val order = ArrayDeque<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun has(id: String) = loaded.containsKey(id)

    fun get(id: String): PoseArt? = loaded[id]

    fun spec(id: String): PoseSpec? = specs[id]

    fun request(id: String) {
        if (loaded.containsKey(id) || !specs.containsKey(id) || !loading.add(id)) return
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
        val n = (MESH_X + 1) * (MESH_Y + 1)
        val hair = FloatArray(n) { i ->
            val c = s.hair?.getOrNull(i)
            if (c == null || c !in '0'..'9') 0f else (c - '0') / 9f
        }
        val lips = if (s.lips == 0) null else BitmapFactory.decodeResource(context.resources, s.lips, opts)
        return PoseArt(s, full.asImageBitmap(), full, bmp(s.blink), bmp(s.clean), bmp(s.cut), lips?.asImageBitmap(), lips, hair)
    }

    companion object {
        private const val MAX_LOADED = 4
        const val MESH_X = 12
        const val MESH_Y = 20
    }
}

/**
 * Chooses which picture of her to show: it follows her mood and what she is
 * doing, gestures during long replies (changing at natural pauses), plays a
 * little "turn around" when she appears, waves while greeting, and keeps a
 * smooth face-matched cross-fade between pictures.
 */
internal class PoseDirector(private val character: Character) {
    var current = character.introPoses.firstOrNull() ?: character.basePose
        private set
    var previous: String? = null
        private set
    /** 0 → 1 while a new pose fades in (eased). */
    var fade = 1f
        private set
    var fadeSeconds = FADE_SECONDS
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
    private var nextGlance = 16f
    private var nextGesture = 5f
    private var introStep = 0
    private var introDone = character.introPoses.isEmpty()
    private var greeted = false
    private var greetStep = -1
    private val rnd = Random(System.nanoTime())

    private fun speaks(bank: PoseBank, id: String) = bank.spec(id)?.talk != false

    fun update(t: Float, dt: Float, phase: Phase, mood: String, mouthOpen: Float, bank: PoseBank) {
        justSwitched = false
        fade = (fade + dt / fadeSeconds).coerceAtMost(1f)
        if (fade >= 1f) previous = null

        // 1. When she first appears: she turns around towards you.
        if (!introDone) {
            val seq = character.introPoses
            seq.getOrNull(introStep + 1)?.let { bank.request(it) }
            val hold = INTRO_HOLD.getOrElse(introStep) { 1f }
            if (phase == Phase.LISTENING || phase == Phase.THINKING) {
                introDone = true
            } else if (fade >= 1f && t - since > hold) {
                introStep++
                if (introStep < seq.size) switchTo(seq[introStep], t, bank, 0.42f) else introDone = true
            }
            pending?.let { if (bank.has(it)) switchTo(it, t, bank, 0.42f) }
            if (!introDone) {
                bank.touch(current)
                return
            }
        }

        // 2. The first time she speaks: a little wave.
        if (phase == Phase.SPEAKING && !greeted && character.greetPoses.isNotEmpty()) {
            greeted = true
            greetStep = 0
            lastMood = mood
            lastPhase = phase
            switchTo(character.greetPoses[0], t, bank, 0.35f)
        }
        if (greetStep >= 0) {
            val seq = character.greetPoses
            seq.getOrNull(greetStep + 1)?.let { bank.request(it) }
            if (phase != Phase.SPEAKING) {
                greetStep = -1
            } else if (t - since > 1.1f && fade >= 1f) {
                greetStep++
                if (greetStep < seq.size) {
                    switchTo(seq[greetStep], t, bank, 0.4f)
                } else {
                    greetStep = -1
                    lastMood = "" // fall through to her mood pose
                }
            }
            if (greetStep >= 0) {
                pending?.let { if (bank.has(it)) switchTo(it, t, bank, 0.4f) }
                bank.touch(current)
                return
            }
        }

        val list = choices(phase, mood, bank)
        // Warm up only the next picture (big pictures: only a few fit in memory).
        bank.request(list[(index + 1) % list.size])

        val changed = mood != lastMood || phase != lastPhase
        if (changed) {
            lastMood = mood
            lastPhase = phase
            index = rnd.nextInt(list.size)
            nextGesture = t + 4.5f + rnd.nextFloat() * 3f
            // A speaking pose must be able to move its mouth.
            switchTo(list[index], t, bank, if (phase == Phase.SPEAKING) 0.38f else FADE_SECONDS)
        } else when (phase) {
            Phase.SPEAKING -> if (list.size > 1 && t > nextGesture && (mouthOpen < 0.12f || t > nextGesture + 4f)) {
                // Long reply: change gesture at a little pause between words, like a real person.
                index++
                nextGesture = t + 4.5f + rnd.nextFloat() * 3.5f
                switchTo(list[index % list.size], t, bank, 0.5f)
            }
            Phase.THINKING -> if (list.size > 1 && t - since > 2.3f) {
                index++
                switchTo(list[index % list.size], t, bank, 0.7f)
            }
            Phase.LISTENING -> if (list.size > 1 && t - since > 7f) {
                index++
                switchTo(list[index % list.size], t, bank, 0.8f)
            }
            Phase.IDLE -> {
                val home = list.first()
                if (t > nextGlance && current == home && character.glancePoses.isNotEmpty()) {
                    // Every so often she glances away, smiles to herself or plays with her hair.
                    val g = character.glancePoses[rnd.nextInt(character.glancePoses.size)]
                    glanceUntil = t + 2.4f + rnd.nextFloat() * 2f
                    nextGlance = t + 14f + rnd.nextFloat() * 16f
                    switchTo(g, t, bank, 0.7f)
                } else if (current != home && t > glanceUntil && t - since > 2.5f) {
                    switchTo(home, t, bank, 0.75f)
                }
            }
        }
        pending?.let { if (bank.has(it)) switchTo(it, t, bank, fadeSeconds) }
        bank.touch(current)
    }

    private fun switchTo(id: String, t: Float, bank: PoseBank, seconds: Float) {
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
        // If a fade is still running, start the new one from what's on screen now.
        previous = if (fade < 0.5f && previous != null) previous else current
        current = id
        fade = 0f
        fadeSeconds = seconds
        since = t
        justSwitched = true
    }

    private fun choices(phase: Phase, mood: String, bank: PoseBank): List<String> {
        val raw = when (phase) {
            Phase.THINKING -> character.thinkingPoses
            Phase.LISTENING -> character.listeningPoses
            Phase.IDLE -> when (mood) {
                "sad" -> listOf(character.moodPoses["sad"]?.first() ?: character.basePose)
                "shy", "love", "embarrassed" -> listOf(character.moodPoses[mood]?.first() ?: character.basePose)
                else -> listOf(character.basePose)
            }
            Phase.SPEAKING -> character.moodPoses[mood] ?: character.moodPoses["calm"] ?: listOf(character.basePose)
        }
        if (phase != Phase.SPEAKING) return raw
        val talking = raw.filter { speaks(bank, it) }
        return talking.ifEmpty { listOf(character.basePose) }
    }

    companion object {
        private const val FADE_SECONDS = 0.55f
        private val INTRO_HOLD = floatArrayOf(0.9f, 0.32f, 0.32f, 1.2f)
    }
}
