package com.marin.talkingai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import com.marin.talkingai.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Where things are on Marin's picture (pixels of marin_base.jpg). */
private object Rig {
    const val W = 1792f
    const val H = 2388f
    const val FACE_X = 878f
    const val FACE_Y = 700f
    val HEAD_TOP_LEFT = Offset(400f, 180f)
    const val HEAD_W = 950
    const val HEAD_H = 1000
    val NECK = Offset(880f, 1060f)
    val EYES_TOP_LEFT = Offset(597f, 550f)
    val MOUTH_CLEAN_TOP_LEFT = Offset(778f, 839f)
    val MOUTH = Offset(836f, 881f)
    const val MOUTH_ROT = 17f
    val CHEEK_L = Offset(742f, 748f)
    val CHEEK_R = Offset(1008f, 778f)
}

/** All the pictures the stage needs, decoded once. */
class StageArt(
    val base: ImageBitmap,
    val head: ImageBitmap,
    val eyesClosed: ImageBitmap,
    val eyesHappy: ImageBitmap,
    val mouthClean: ImageBitmap,
) {
    companion object {
        fun load(context: Context): StageArt {
            val res = context.resources
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            fun bmp(id: Int) = BitmapFactory.decodeResource(res, id, opts)
            val base = bmp(R.drawable.marin_base)
            // Head layer = the face area of the picture with soft edges, so it can tilt and nod.
            val maskSmall = bmp(R.drawable.marin_head_mask)
            val mask = Bitmap.createScaledBitmap(maskSmall, Rig.HEAD_W, Rig.HEAD_H, true)
            val head = Bitmap.createBitmap(
                base, Rig.HEAD_TOP_LEFT.x.toInt(), Rig.HEAD_TOP_LEFT.y.toInt(), Rig.HEAD_W, Rig.HEAD_H,
            ).copy(Bitmap.Config.ARGB_8888, true)
            val px = IntArray(Rig.HEAD_W * Rig.HEAD_H)
            val mx = IntArray(Rig.HEAD_W * Rig.HEAD_H)
            head.getPixels(px, 0, Rig.HEAD_W, 0, 0, Rig.HEAD_W, Rig.HEAD_H)
            mask.getPixels(mx, 0, Rig.HEAD_W, 0, 0, Rig.HEAD_W, Rig.HEAD_H)
            for (i in px.indices) {
                val a = (mx[i] shr 16) and 0xFF
                px[i] = (a shl 24) or (px[i] and 0x00FFFFFF)
            }
            head.setPixels(px, 0, Rig.HEAD_W, 0, 0, Rig.HEAD_W, Rig.HEAD_H)
            mask.recycle()
            maskSmall.recycle()
            return StageArt(
                base = base.asImageBitmap(),
                head = head.asImageBitmap(),
                eyesClosed = bmp(R.drawable.marin_eyes_closed).asImageBitmap(),
                eyesHappy = bmp(R.drawable.marin_eyes_happy).asImageBitmap(),
                mouthClean = bmp(R.drawable.marin_mouth_clean).asImageBitmap(),
            )
        }
    }
}

private enum class PKind { HEART, SPARK, MOTE, DROP }

private class Particle(
    var x: Float, var y: Float, var vx: Float, var vy: Float,
    var life: Float, val maxLife: Float, val size: Float, val kind: PKind, var rot: Float,
)

/** Keeps the smooth, organic motion state between frames. */
private class Animator {
    var last = 0L
    var t = 0f
    var mouthOpen = 0f
    var mouthWide = 0f
    var mouthAlpha = 0f
    var eyesClosed = 0f
    var happyEyes = 0f
    var nextBlink = 2f
    var blinkStart = -10f
    var doubleBlink = false
    var happyUntil = 0f
    var tilt = 0f
    var nod = 0f
    var zoom = 1f
    var blush = 0.15f
    var bounce = 0f
    var bounceV = 0f
    var lastPhase = Phase.IDLE
    var lastMood = ""
    var tint = 0f
    var lastPeak = 0f
    val particles = ArrayList<Particle>()
    val rnd = Random(7)

    fun approach(cur: Float, target: Float, rate: Float, dt: Float) = cur + (target - cur) * (1f - exp(-rate * dt))
}

@Composable
internal fun MarinStage(
    character: Character,
    phase: Phase,
    mood: String,
    mouth: () -> Pair<Float, Float>,
    micLevel: () -> Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val art by produceState<StageArt?>(null, character.hasRiggedBase) {
        if (!character.hasRiggedBase) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            try {
                StageArt.load(context)
            } catch (e: Throwable) {
                com.marin.talkingai.data.CrashLog.record(context, "Could not load Marin's pictures", e)
                null
            }
        }
    }
    val anim = remember { Animator() }
    val bank = remember(character.id) { PoseBank(context, character.poses) }
    val director = remember(character.id) { PoseDirector(character) }
    var frame by remember { mutableLongStateOf(0L) }
    // Full frame rate only while she talks or listens; half rate when idle (saves battery).
    val fast = androidx.compose.runtime.rememberUpdatedState(phase == Phase.SPEAKING || phase == Phase.LISTENING)
    LaunchedEffect(Unit) {
        var odd = false
        while (true) withFrameNanos {
            odd = !odd
            if (fast.value || odd) frame = it
        }
    }

    Canvas(modifier.fillMaxSize()) {
        val now = frame
        val a = art
        drawRect(NightBrown)
        if (now == 0L) return@Canvas
        if (character.hasRiggedBase && a == null) return@Canvas
        if (!character.hasRiggedBase && !bank.has(character.basePose)) {
            bank.request(character.basePose)
            return@Canvas
        }
        val dt = if (anim.last == 0L) 0.016f else ((now - anim.last) / 1e9f).coerceIn(0f, 0.1f)
        anim.last = now
        anim.t += dt
        step(anim, dt, phase, mood, mouth(), micLevel())
        director.update(anim.t, dt, phase, mood, bank)
        if (director.justSwitched) anim.bounceV -= 45f
        fun drawId(id: String, alpha: Float) {
            val pose = if (id == PoseBank.BASE) null else bank.get(id)
            when {
                pose != null -> drawPose(pose, anim, mood, alpha)
                a != null -> drawMarin(a, anim, mood, alpha)
                else -> bank.get(character.basePose)?.let { drawPose(it, anim, mood, alpha) }
            }
        }
        val prev = director.previous
        if (prev != null && director.fade < 1f) {
            drawId(prev, 1f)
            drawId(director.current, director.fade)
        } else {
            drawId(director.current, 1f)
        }
        drawAtmosphere(anim, phase)
        drawEffects(anim, phase, mood, dt)
    }
}

private fun step(an: Animator, dt: Float, phase: Phase, mood: String, m: Pair<Float, Float>, mic: Float) {
    val t = an.t
    val speaking = phase == Phase.SPEAKING

    // Mood or phase changes trigger little reactions.
    if (phase != an.lastPhase) {
        if (phase == Phase.SPEAKING && mood in setOf("happy", "laughing", "excited", "playful", "love")) {
            an.happyUntil = t + 1.1f
            an.bounceV = -90f
        }
        if (phase == Phase.LISTENING) an.bounceV = -40f
        an.lastPhase = phase
    }
    if (mood != an.lastMood) {
        if (mood == "surprised") an.bounceV = -140f
        if (mood == "excited") an.bounceV = -120f
        an.lastMood = mood
    }

    // Mouth: follows the voice, fast to open, a bit slower to close.
    val (open, wide) = if (speaking) m else 0f to 0f
    an.mouthOpen = an.approach(an.mouthOpen, open, if (open > an.mouthOpen) 38f else 22f, dt)
    an.mouthWide = an.approach(an.mouthWide, wide, 14f, dt)
    an.mouthAlpha = an.approach(an.mouthAlpha, if (speaking) 1f else 0f, 14f, dt)

    // Happy "^ ^" eyes now and then on loud, cheerful moments.
    if (speaking && open > 0.85f && t - an.lastPeak > 3.5f && mood in setOf("happy", "laughing", "excited", "playful", "love")) {
        an.lastPeak = t
        if (an.rnd.nextFloat() < 0.35f) an.happyUntil = t + 0.7f
    }
    an.happyEyes = an.approach(an.happyEyes, if (t < an.happyUntil) 1f else 0f, 18f, dt)

    // Natural blinking (more often while listening).
    if (t >= an.nextBlink && an.happyEyes < 0.1f) {
        an.blinkStart = t
        an.doubleBlink = an.rnd.nextFloat() < 0.2f
        val gap = if (phase == Phase.LISTENING) 2.2f else 3.4f
        an.nextBlink = t + gap + an.rnd.nextFloat() * 2.6f
    }
    val bt = t - an.blinkStart
    an.eyesClosed = blinkCurve(bt) + if (an.doubleBlink) blinkCurve(bt - 0.24f) else 0f

    // Head: gentle idle drift + mood pose + nods with the voice.
    val moodTilt = when (mood) {
        "shy" -> 1.3f
        "love" -> 1.0f
        "playful" -> -0.9f
        "thinking" -> -1.2f
        "sad" -> -0.5f
        else -> 0f
    }
    val phaseTilt = when (phase) {
        Phase.LISTENING -> 0.9f
        Phase.THINKING -> -1.1f
        else -> 0f
    }
    val idle = sin(t * 0.9f) * 0.45f + sin(t * 0.37f + 1f) * 0.35f
    val talk = if (speaking) (an.mouthOpen - 0.35f) * 0.7f + sin(t * 2.3f) * 0.25f else 0f
    an.tilt = an.approach(an.tilt, (idle + moodTilt + phaseTilt + talk).coerceIn(-1.6f, 1.6f), 3.5f, dt)
    val nodTarget = when {
        speaking -> an.mouthOpen * 6f - 1f
        phase == Phase.THINKING -> -5f
        phase == Phase.LISTENING -> 3f + mic * 3f
        mood == "sad" -> 5f
        else -> sin(t * 0.7f) * 1.5f
    }
    an.nod = an.approach(an.nod, nodTarget, 9f, dt)

    // A little hop (spring) for excitement / surprise.
    an.bounceV += (-an.bounce * 220f - an.bounceV * 14f) * dt
    an.bounce += an.bounceV * dt

    // Camera: slow drift, leans in when she listens or talks.
    // Never below 1: the picture must always cover the whole screen.
    val zoomTarget = 1f + 0.006f * (1f + sin(t * 0.11f)) + when (phase) {
        Phase.LISTENING -> 0.035f
        Phase.SPEAKING -> 0.02f
        Phase.THINKING -> 0.01f
        Phase.IDLE -> 0f
    }
    an.zoom = an.approach(an.zoom, zoomTarget, 1.2f, dt)

    val blushTarget = when (mood) {
        "love" -> 0.6f
        "shy", "embarrassed" -> 0.55f
        "happy", "laughing", "excited", "playful" -> 0.3f
        else -> 0.14f
    }
    an.blush = an.approach(an.blush, blushTarget, 2f, dt)
    an.tint = an.approach(an.tint, if (mood == "sad") 1f else 0f, 1.5f, dt)
}

private fun safeClamp(v: Float, lo: Float, hi: Float): Float =
    if (lo > hi) (lo + hi) / 2f else v.coerceIn(lo, hi)

/** 0 → 1 → 0 over ~0.17 s. */
private fun blinkCurve(x: Float): Float = when {
    x < 0f -> 0f
    x < 0.05f -> x / 0.05f
    x < 0.09f -> 1f
    x < 0.17f -> 1f - (x - 0.09f) / 0.08f
    else -> 0f
}

private fun DrawScope.drawMarin(a: StageArt, an: Animator, mood: String, am: Float) {
    val t = an.t
    val cw = size.width
    val ch = size.height
    val s = max(cw / Rig.W, ch / Rig.H) * max(1f, an.zoom)
    // Keep her face centred horizontally and in the upper third of the screen
    // (safe clamping: the allowed range can never be empty).
    val ox = safeClamp(cw / 2f - Rig.FACE_X * s, cw - Rig.W * s, 0f)
    val oy = safeClamp(ch * 0.34f - Rig.FACE_Y * s, ch - Rig.H * s, 0f)
    val sway = sin(t * 0.55f) * 0.35f + sin(t * 0.23f) * 0.2f
    val breath = 1f + 0.0055f * sin(t * 1.55f)
    val bottom = Offset(Rig.W / 2f, Rig.H)

    withTransform({
        translate(ox, oy + an.bounce * s)
        scale(s, s, Offset.Zero)
        rotate(sway, bottom)
        scale(1f, breath, bottom)
    }) {
        drawImage(a.base, alpha = am)
        withTransform({
            rotate(an.tilt, Rig.NECK)
            translate(0f, an.nod)
        }) {
            drawImage(a.head, Rig.HEAD_TOP_LEFT, alpha = am)

            // Cheek blush.
            val pulse = 0.04f * sin(t * 2.1f)
            for (c in listOf(Rig.CHEEK_L, Rig.CHEEK_R)) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(Color(0xFFFF6F8E).copy(alpha = (an.blush + pulse).coerceIn(0f, 0.8f) * am), Color.Transparent),
                        center = c, radius = 62f,
                    ),
                    radius = 62f, center = c,
                )
            }

            // Mouth that follows her voice.
            if (an.mouthAlpha > 0.01f) {
                drawImage(a.mouthClean, Rig.MOUTH_CLEAN_TOP_LEFT, alpha = an.mouthAlpha * am)
                drawMouth(an.mouthOpen, an.mouthWide, an.mouthAlpha * am, mood)
            }

            // Eyes: blink and happy eyes.
            if (an.happyEyes > 0.02f) drawImage(a.eyesHappy, Rig.EYES_TOP_LEFT, alpha = an.happyEyes.coerceIn(0f, 1f) * am)
            val closed = an.eyesClosed.coerceIn(0f, 1f) * (1f - an.happyEyes)
            if (closed > 0.45f) drawImage(a.eyesClosed, Rig.EYES_TOP_LEFT, alpha = am)
        }
    }
}

/** One of the expression poses, with blinking and a mouth that follows her voice. */
private fun DrawScope.drawPose(p: PoseArt, an: Animator, mood: String, am: Float) {
    val sp = p.spec
    val t = an.t
    val cw = size.width
    val ch = size.height
    val s = max(cw / sp.w, ch / sp.h) * max(1f, an.zoom)
    val ox = safeClamp(cw / 2f - sp.faceX * s, cw - sp.w * s, 0f)
    val oy = safeClamp(ch * 0.36f - sp.faceY * s, ch - sp.h * s, 0f)
    // The room stays still; only her body breathes and her head moves.
    val breath = 1f + 0.0025f * sin(t * 1.55f)
    val bottom = Offset(sp.w / 2f, sp.h)
    val neck = Offset(sp.faceX, sp.faceY + sp.w * 0.32f)

    withTransform({
        translate(ox, oy + an.bounce * s * 0.5f)
        scale(s, s, Offset.Zero)
        scale(1f, breath, bottom)
    }) {
        drawImage(p.image, alpha = am)
        withTransform({
            rotate(an.tilt * 0.9f, neck)
            translate(0f, an.nod * 0.6f)
        }) {
            p.head?.let { drawImage(it, Offset(p.headX, p.headY), alpha = am) }
            val ma = an.mouthAlpha * am
            val cut = p.cut
            if (ma > 0.01f && sp.squash && p.clean != null && cut != null) {
                // Her own open mouth, opened and closed with the voice.
                drawImage(p.clean, Offset(sp.cleanX, sp.cleanY), alpha = ma)
                val f = 0.16f + 0.84f * an.mouthOpen
                withTransform({ scale(1f + 0.08f * (an.mouthWide - 0.4f), f, Offset(sp.mouthX, sp.mouthTop)) }) {
                    drawImage(cut, Offset(sp.cutX, sp.cutY), alpha = ma)
                }
            } else if (ma > 0.01f && p.lips != null && sp.lineY != null) {
                // Her lower lip (and chin) really drops: the lips part along her own lip line.
                drawLipsMesh(p, an.mouthOpen * an.mouthAlpha, an.mouthWide, am)
            } else if (ma > 0.01f && sp.hasMouth && sp.mouthW > 0f) {
                drawInnerMouth(an.mouthOpen, an.mouthWide, ma, Offset(sp.mouthX, sp.mouthY), sp.mouthRot, sp.mouthW)
            }
            val blink = p.blink
            // A real blink is quick: show it fully closed or not at all (no see-through eyes).
            if (blink != null && an.eyesClosed > 0.45f) drawImage(blink, Offset(sp.blinkX, sp.blinkY), alpha = am)
        }
    }
}

/**
 * Mouth that opens like a 2D animation rig: the upper lip stays on her drawn lip
 * line, the lower lip and chin move down (most in the middle, not at the
 * corners), and the inside of the mouth shows in between.
 */
private fun DrawScope.drawLipsMesh(p: PoseArt, open: Float, wide: Float, alpha: Float) {
    val sp = p.spec
    val lips = p.lips ?: return
    val line = sp.lineY ?: return
    val lw = lips.width
    val lh = lips.height
    val n = line.size - 1
    val h = sp.mouthW * 0.24f * open * (1f - 0.25f * wide)
    if (h < 0.8f) return
    fun lineAt(x: Float): Float {
        val u = (x / (lw - 1) * n).coerceIn(0f, n.toFloat())
        val i = u.toInt().coerceAtMost(n - 1)
        val t = u - i
        return line[i] * (1 - t) + line[i + 1] * t
    }
    fun shift(x: Float): Float {
        val u = x / (lw - 1)
        if (u <= sp.smileL || u >= sp.smileR) return 0f
        val v = (u - sp.smileL) / (sp.smileR - sp.smileL)
        return h * sin(PI.toFloat() * v).pow(1.3f)
    }
    val left = sp.smileL * (lw - 1)
    val right = sp.smileR * (lw - 1)
    // Inside of the mouth.
    val inside = Path().apply {
        var x = left
        moveTo(sp.lipsX + x, lineAt(x) + 1.2f)
        while (x <= right) {
            lineTo(sp.lipsX + x, lineAt(x) + 1.2f)
            x += 2f
        }
        x = right
        while (x >= left) {
            lineTo(sp.lipsX + x, lineAt(x) + max(1.2f, shift(x) + 0.5f))
            x -= 2f
        }
        close()
    }
    drawPath(inside, Color(0xFF5A1E26), alpha = alpha)
    clipPath(inside) {
        val cx = sp.lipsX + (left + right) / 2f
        val tw = (right - left) * 0.42f
        val top = lineAt((left + right) / 2f)
        drawOval(
            Color(0xFFD9707F),
            topLeft = Offset(cx - tw / 2f, top + h * 0.5f),
            size = androidx.compose.ui.geometry.Size(tw, h * 0.95f),
            alpha = alpha,
        )
        if (open > 0.6f) {
            drawRect(
                Color(0xFFF5F0EC),
                topLeft = Offset(cx - tw * 0.75f, top + 0.8f),
                size = androidx.compose.ui.geometry.Size(tw * 1.5f, h * 0.14f + 0.8f),
                alpha = alpha * 0.85f,
            )
        }
    }
    // Lower lip + chin, column by column, moved down by the opening.
    var x = 0
    while (x < lw) {
        val cw = minOf(2, lw - x)
        val s = shift(x + cw / 2f)
        if (s >= 0.3f) {
            val cut = (lineAt(x + cw / 2f) - sp.lipsY - 1f).toInt().coerceIn(0, lh - 1)
            translate(sp.lipsX + x, sp.lipsY + cut + s) {
                drawImage(
                    lips,
                    srcOffset = androidx.compose.ui.unit.IntOffset(x, cut),
                    srcSize = androidx.compose.ui.unit.IntSize(cw, lh - cut),
                    dstOffset = androidx.compose.ui.unit.IntOffset.Zero,
                    dstSize = androidx.compose.ui.unit.IntSize(cw, lh - cut),
                    alpha = alpha,
                )
            }
        }
        x += cw
    }
}

/**
 * A small opening between her lips, sized to her own smile, so the face keeps
 * the artist's mouth shape and just opens with each syllable.
 */
private fun DrawScope.drawInnerMouth(open: Float, wide: Float, alpha: Float, at: Offset, rot: Float, smileW: Float) {
    val w = smileW * (0.46f + 0.12f * wide) * (0.85f + 0.15f * open)
    val h = smileW * 0.30f * open * (1f - 0.3f * wide)
    if (h < 1.2f) return
    withTransform({
        translate(at.x, at.y)
        rotate(rot, Offset.Zero)
    }) {
        // Opens downward from her lip line.
        val top = 0.5f
        val shape = Path().apply {
            moveTo(-w / 2, top)
            cubicTo(-w * 0.2f, top + h * 0.05f, w * 0.2f, top + h * 0.05f, w / 2, top)
            cubicTo(w * 0.42f, top + h * 1.25f, -w * 0.42f, top + h * 1.25f, -w / 2, top)
            close()
        }
        drawPath(shape, Color(0xFF5E2129), alpha = alpha)
        clipPath(shape) {
            val tw = w * 0.6f
            drawOval(
                Color(0xFFD9707F),
                topLeft = Offset(-tw / 2, top + h * 0.5f),
                size = androidx.compose.ui.geometry.Size(tw, h * 0.9f),
                alpha = alpha,
            )
            if (open > 0.55f) {
                drawRect(
                    Color(0xFFF7F2EE),
                    topLeft = Offset(-w * 0.32f, top - 2f),
                    size = androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.16f + 1f),
                    alpha = alpha * 0.9f,
                )
            }
        }
        drawPath(shape, Color(0xFF3E1A1C), alpha = alpha * 0.55f, style = Stroke(width = 1.6f))
    }
}

/** Light, colour and vignette over whichever pose is showing. */
private fun DrawScope.drawAtmosphere(an: Animator, phase: Phase) {
    val t = an.t
    val cw = size.width
    val ch = size.height

    // Warm candle light that flickers softly.
    val flicker = 0.5f + 0.25f * sin(t * 7.3f) + 0.15f * sin(t * 13.1f + 1f) + 0.1f * sin(t * 3.1f)
    drawRect(
        Brush.radialGradient(
            listOf(Color(0xFFFFB25C).copy(alpha = 0.10f + 0.05f * flicker), Color.Transparent),
            center = Offset(0f, ch * 0.3f), radius = cw * 0.9f,
        ),
    )
    drawRect(
        Brush.radialGradient(
            listOf(Color(0xFFFFB25C).copy(alpha = 0.08f + 0.05f * (1f - flicker)), Color.Transparent),
            center = Offset(cw, ch * 0.22f), radius = cw * 0.8f,
        ),
    )
    if (an.tint > 0.01f) drawRect(Color(0xFF3A5A9A).copy(alpha = 0.12f * an.tint))
    if (phase == Phase.LISTENING) {
        drawRect(
            Brush.radialGradient(
                listOf(Color.Transparent, MarinPink.copy(alpha = 0.10f)),
                center = Offset(cw / 2, ch * 0.45f), radius = max(cw, ch) * 0.75f,
            ),
        )
    }
    // Vignette so the controls stay readable.
    drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.16f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.78f)))
}

/** Anime-style mouth drawn at the lips' position, shaped by the sound. */
private fun DrawScope.drawMouth(
    open: Float,
    wide: Float,
    alpha: Float,
    mood: String,
    at: Offset = Rig.MOUTH,
    rot: Float = Rig.MOUTH_ROT,
    scale: Float = 1f,
) {
    val outline = Color(0xFF3E1A1C)
    withTransform({
        translate(at.x, at.y)
        rotate(rot, Offset.Zero)
        scale(scale, scale, Offset.Zero)
    }) {
        if (open < 0.07f) {
            val smile = if (mood in setOf("happy", "excited", "playful", "love", "shy")) 4.5f else 2.5f
            val p = Path().apply {
                moveTo(-15f, -0.5f)
                quadraticBezierTo(0f, smile * 2f, 15f, -0.5f)
            }
            drawPath(p, Color(0xFF461C1E), alpha = alpha, style = Stroke(width = 3.2f, cap = StrokeCap.Round))
            return@withTransform
        }
        val w = 40f + 16f * wide - 8f * (1f - wide) * open
        val h = 3f + 30f * open * (1f - 0.3f * wide)
        val lift = -h * 0.18f - 1.5f
        val top = Path().apply {
            moveTo(-w / 2, 0f)
            cubicTo(-w * 0.25f, lift, w * 0.25f, lift, w / 2, 0f)
        }
        val shape = Path().apply {
            moveTo(-w / 2, 0f)
            cubicTo(-w * 0.25f, lift, w * 0.25f, lift, w / 2, 0f)
            cubicTo(w * 0.42f, h * 1.15f, -w * 0.42f, h * 1.15f, -w / 2, 0f)
            close()
        }
        drawPath(shape, Color(0xFF7A2A34), alpha = alpha)
        clipPath(shape) {
            val tw = w * 0.62f
            val tongue = Path().apply {
                moveTo(-tw / 2, h * 0.95f)
                cubicTo(-tw / 2, h * 0.35f, tw / 2, h * 0.35f, tw / 2, h * 0.95f)
                lineTo(tw / 2, h * 1.3f)
                lineTo(-tw / 2, h * 1.3f)
                close()
            }
            drawPath(tongue, Color(0xFFE6788A), alpha = alpha)
            if (open > 0.45f && wide > 0.3f) {
                val teeth = Path().apply {
                    moveTo(-w * 0.42f, -0.5f)
                    cubicTo(-w * 0.2f, h * 0.22f, w * 0.2f, h * 0.22f, w * 0.42f, -0.5f)
                    lineTo(w * 0.42f, -4f)
                    lineTo(-w * 0.42f, -4f)
                    close()
                }
                drawPath(teeth, Color(0xFFFAF6F2), alpha = alpha)
            }
        }
        val bottom = Path().apply {
            moveTo(w / 2, 0f)
            cubicTo(w * 0.42f, h * 1.15f, -w * 0.42f, h * 1.15f, -w / 2, 0f)
        }
        drawPath(bottom, Color(0xFF6E2D30), alpha = alpha * 0.9f, style = Stroke(width = 1.8f, cap = StrokeCap.Round))
        drawPath(top, outline, alpha = alpha, style = Stroke(width = 3.4f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawEffects(an: Animator, phase: Phase, mood: String, dt: Float) {
    val cw = size.width
    val ch = size.height
    val r = an.rnd
    val headX = cw / 2f
    val headY = ch * 0.30f

    // Spawn.
    if (r.nextFloat() < dt * 2.2f) {
        an.particles += Particle(r.nextFloat() * cw, ch * (0.5f + r.nextFloat() * 0.5f), (r.nextFloat() - 0.5f) * 12f, -12f - r.nextFloat() * 18f, 0f, 7f + r.nextFloat() * 5f, 2f + r.nextFloat() * 4f, PKind.MOTE, 0f)
    }
    val speaking = phase == Phase.SPEAKING
    val heartRate = when {
        mood == "love" -> 2.2f
        mood == "shy" && speaking -> 0.8f
        else -> 0f
    }
    if (r.nextFloat() < dt * heartRate) {
        val side = if (r.nextBoolean()) -1 else 1
        an.particles += Particle(headX + side * cw * (0.22f + r.nextFloat() * 0.15f), headY + r.nextFloat() * ch * 0.1f, side * 10f, -45f - r.nextFloat() * 25f, 0f, 2.6f, 18f + r.nextFloat() * 14f, PKind.HEART, (r.nextFloat() - 0.5f) * 30f)
    }
    val sparkRate = when (mood) {
        "excited" -> if (speaking) 4f else 1.2f
        "happy", "playful" -> if (speaking) 1.6f else 0.4f
        "surprised" -> 2f
        else -> 0f
    }
    if (r.nextFloat() < dt * sparkRate) {
        val ang = r.nextFloat() * 2f * PI.toFloat()
        val rad = cw * (0.28f + r.nextFloat() * 0.18f)
        an.particles += Particle(headX + cos(ang) * rad, headY + sin(ang) * rad * 0.8f, 0f, -10f, 0f, 1.4f, 10f + r.nextFloat() * 12f, PKind.SPARK, r.nextFloat() * 90f)
    }
    if (mood == "sad" && r.nextFloat() < dt * 0.6f) {
        an.particles += Particle(r.nextFloat() * cw, -10f, 0f, 160f + r.nextFloat() * 60f, 0f, 6f, 10f, PKind.DROP, 0f)
    }

    // Update + draw.
    val it = an.particles.iterator()
    while (it.hasNext()) {
        val p = it.next()
        p.life += dt
        if (p.life >= p.maxLife || p.y < -60f || p.y > ch + 60f) {
            it.remove()
            continue
        }
        p.x += p.vx * dt + if (p.kind == PKind.MOTE || p.kind == PKind.HEART) sin(an.t * 1.3f + p.y * 0.01f) * 8f * dt else 0f
        p.y += p.vy * dt
        val u = p.life / p.maxLife
        val fade = min(1f, u * 5f) * min(1f, (1f - u) * 3f)
        when (p.kind) {
            PKind.MOTE -> drawCircle(Color(0xFFFFD9A0).copy(alpha = 0.35f * fade), p.size, Offset(p.x, p.y))
            PKind.HEART -> drawHeart(Offset(p.x, p.y), p.size * (0.8f + 0.2f * sin(an.t * 6f)), p.rot, Color(0xFFFF6F9C).copy(alpha = 0.85f * fade))
            PKind.SPARK -> drawSpark(Offset(p.x, p.y), p.size * (0.6f + 0.4f * sin(u * PI.toFloat())), p.rot + u * 90f, MarinGold.copy(alpha = fade))
            PKind.DROP -> drawLine(Color(0xFFAFC8FF).copy(alpha = 0.35f * fade), Offset(p.x, p.y), Offset(p.x, p.y + p.size * 2.2f), strokeWidth = 2f)
        }
    }
    if (an.particles.size > 120) an.particles.subList(0, an.particles.size - 120).clear()

    // "Thinking" dots near her head.
    if (phase == Phase.THINKING) {
        for (i in 0..2) {
            val ph = (an.t * 2.2f - i * 0.35f)
            val up = abs(sin(ph)) * 14f
            drawCircle(
                Color.White.copy(alpha = 0.55f + 0.35f * abs(sin(ph))),
                radius = 9f + i * 2f,
                center = Offset(cw * 0.72f + i * 30f, ch * 0.13f - i * 26f - up),
            )
        }
    }
}

private fun DrawScope.drawHeart(c: Offset, size: Float, rotDeg: Float, color: Color) {
    rotate(rotDeg, c) {
        translate(c.x, c.y) {
            val s = size
            val p = Path().apply {
                moveTo(0f, s * 0.35f)
                cubicTo(-s * 0.9f, -s * 0.25f, -s * 0.35f, -s * 0.95f, 0f, -s * 0.38f)
                cubicTo(s * 0.35f, -s * 0.95f, s * 0.9f, -s * 0.25f, 0f, s * 0.35f)
                close()
            }
            drawPath(p, color)
        }
    }
}

private fun DrawScope.drawSpark(c: Offset, size: Float, rotDeg: Float, color: Color) {
    rotate(rotDeg, c) {
        translate(c.x, c.y) {
            val s = size
            val k = s * 0.22f
            val p = Path().apply {
                moveTo(0f, -s); lineTo(k, -k); lineTo(s, 0f); lineTo(k, k)
                lineTo(0f, s); lineTo(-k, k); lineTo(-s, 0f); lineTo(-k, -k); close()
            }
            drawPath(p, color)
        }
    }
}
