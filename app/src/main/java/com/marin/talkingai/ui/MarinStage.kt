package com.marin.talkingai.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Her face (eye distance) is this share of the screen width, in every pose. */
private const val FACE_FRAC = 0.31f
/** Her eyes sit this far down the screen. */
private const val FACE_Y = 0.34f
/** Mouth opening while talking, in face units (same in every pose). */
private const val MOUTH_OPEN_MAX = 0.13f
private const val LIP_MESH_X = 24
private const val LIP_MESH_Y = 12

/** A touch brighter, warmer and more vivid than the original pictures. */
private val LOOK = run {
    val s = 1.05f
    val c = 1.05f
    val b = 9f
    val lr = 0.2126f
    val lg = 0.7152f
    val lb = 0.0722f
    val off = 128f * (1f - c) + b
    floatArrayOf(
        c * ((1 - s) * lr + s), c * ((1 - s) * lg), c * ((1 - s) * lb), 0f, off + 3f,
        c * ((1 - s) * lr), c * ((1 - s) * lg + s), c * ((1 - s) * lb), 0f, off,
        c * ((1 - s) * lr), c * ((1 - s) * lg), c * ((1 - s) * lb + s), 0f, off - 2f,
        0f, 0f, 0f, 1f, 0f,
    )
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
    /** Slow loudness of her voice (drives body and head energy). */
    var energy = 0f
    var eyesClosed = 0f
    var nextBlink = 2f
    var blinkStart = -10f
    var doubleBlink = false
    var happyUntil = 0f
    var happy = 0f

    // Head (rigid): tilt in degrees, side shift and nod in "face units" × 100.
    var tilt = 0f
    var headX = 0f
    var nod = 0f
    // A quick nod (emphasis while talking, "mm-hm" while listening), as a spring.
    var kick = 0f
    var kickV = 0f
    var lastKick = 0f
    var lowSince = 0f
    // Hair follows the head a moment later (springs → a little overshoot).
    var hairTilt = 0f
    var hairTiltV = 0f
    var hairX = 0f
    var hairXV = 0f
    var hairNod = 0f
    var hairNodV = 0f

    // Listening: notices when you pause, and nods.
    var micAvg = 0f
    var micLoudFor = 0f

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
    val verts = FloatArray((PoseBank.MESH_X + 1) * (PoseBank.MESH_Y + 1) * 2)
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(LOOK))
    }
    val lipPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(LOOK))
    }
    val lipVerts = FloatArray((LIP_MESH_X + 1) * (LIP_MESH_Y + 1) * 2)
    val composeFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(LOOK.copyOf()))

    fun approach(cur: Float, target: Float, rate: Float, dt: Float) = cur + (target - cur) * (1f - exp(-rate * dt))
}

/** Where a pose's face goes on screen: point between the eyes, and screen pixels per face unit. */
private class Place(val x: Float, val y: Float, val u: Float)

@Composable
internal fun MarinStage(
    character: Character,
    phase: Phase,
    mood: String,
    mouth: () -> Pair<Float, Float>,
    micLevel: () -> Float,
    modifier: Modifier = Modifier,
    /** How visible the buttons are (0 = hidden): the vignette is only as dark as they need. */
    controls: Float = 1f,
) {
    val context = LocalContext.current
    val anim = remember { Animator() }
    val bank = remember(character.id) { PoseBank(context, character.poses) }
    val director = remember(character.id) { PoseDirector(character) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frame = it }
    }

    Canvas(modifier.fillMaxSize()) {
        val now = frame
        drawRect(NightBrown)
        if (now == 0L) return@Canvas
        val dt = if (anim.last == 0L) 0.016f else ((now - anim.last) / 1e9f).coerceIn(0f, 0.1f)
        anim.last = now
        anim.t += dt
        step(anim, dt, phase, mood, mouth(), micLevel())
        director.update(anim.t, dt, phase, mood, anim.mouthOpen * anim.mouthAlpha, bank)
        if (director.justSwitched) anim.bounceV -= 30f
        val cur = bank.get(director.current)
        if (cur == null) {
            bank.request(director.current)
            bank.request(character.basePose)
            bank.get(character.basePose)?.let { drawPose(it, anim, 1f, placeFor(it.spec, anim.zoom)) }
            return@Canvas
        }
        val prevId = director.previous
        val prev = if (prevId != null && director.fade < 1f) bank.get(prevId) else null
        val pc = placeFor(cur.spec, anim.zoom)
        if (prev != null) {
            // Face-matched cross-fade: both pictures move together from the old face
            // position to the new one, so it looks like she moves, not like a cut.
            val e = smooth(director.fade)
            val pp = placeFor(prev.spec, anim.zoom)
            val shared = Place(lerp(pp.x, pc.x, e), lerp(pp.y, pc.y, e), lerp(pp.u, pc.u, e))
            drawPose(prev, anim, 1f, shared)
            drawPose(cur, anim, e, shared)
        } else {
            drawPose(cur, anim, 1f, pc)
        }
        drawAtmosphere(anim, phase, controls)
        drawEffects(anim, phase, mood, dt)
    }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun smooth(x: Float): Float {
    val v = x.coerceIn(0f, 1f)
    return v * v * (3f - 2f * v)
}

private fun DrawScope.placeFor(sp: PoseSpec, zoom: Float): Place {
    val cw = size.width
    val ch = size.height
    val unit = sp.faceUnit
    // Same face size in every pose, but the picture must always cover the width.
    val u = max(cw / sp.w * unit, FACE_FRAC * cw) * max(1f, zoom)
    val s = u / unit
    val ox = safeClamp(cw / 2f - sp.faceX * s, cw - sp.w * s, 0f)
    return Place(ox + sp.faceX * s, ch * FACE_Y, u)
}

private fun step(an: Animator, dt: Float, phase: Phase, mood: String, m: Pair<Float, Float>, mic: Float) {
    val t = an.t
    val speaking = phase == Phase.SPEAKING

    // Mood or phase changes trigger little reactions.
    if (phase != an.lastPhase) {
        if (phase == Phase.SPEAKING && mood in setOf("happy", "laughing", "excited", "playful", "love")) an.bounceV = -60f
        if (phase == Phase.LISTENING) an.kickV += 40f // "I'm listening" — a small nod
        if (phase == Phase.THINKING) an.kickV -= 25f
        an.lastPhase = phase
    }
    if (mood != an.lastMood) {
        if (mood == "surprised") an.bounceV = -110f
        if (mood == "excited") an.bounceV = -90f
        an.lastMood = mood
    }

    // Mouth: follows the voice, fast to open, a bit slower to close.
    val (open, wide) = if (speaking) m else 0f to 0f
    an.mouthOpen = an.approach(an.mouthOpen, open, if (open > an.mouthOpen) 34f else 20f, dt)
    an.mouthWide = an.approach(an.mouthWide, wide, 12f, dt)
    an.mouthAlpha = an.approach(an.mouthAlpha, if (speaking) 1f else 0f, 12f, dt)
    an.energy = an.approach(an.energy, if (speaking) open else 0f, 3.5f, dt)

    // Emphasis: a loud syllable after a quiet moment → a small nod, like people do.
    if (speaking) {
        if (open < 0.25f) an.lowSince += dt else {
            if (open > 0.8f && an.lowSince > 0.18f && t - an.lastKick > 0.9f) {
                an.kickV += 55f + an.rnd.nextFloat() * 35f
                an.lastKick = t
            }
            an.lowSince = 0f
        }
    }
    // Listening: while you talk she nods now and then; when you pause she nods once.
    if (phase == Phase.LISTENING) {
        an.micAvg = an.approach(an.micAvg, mic, 6f, dt)
        if (an.micAvg > 0.18f) {
            an.micLoudFor += dt
            if (an.micLoudFor > 2.6f && t - an.lastKick > 2.6f) {
                an.kickV += 35f
                an.lastKick = t
            }
        } else {
            if (an.micLoudFor > 0.6f && t - an.lastKick > 0.8f) {
                an.kickV += 60f
                an.lastKick = t
            }
            an.micLoudFor = 0f
        }
    } else {
        an.micLoudFor = 0f
    }
    an.kickV += (-an.kick * 160f - an.kickV * 13f) * dt
    an.kick += an.kickV * dt

    // Happy "^ ^" moments on loud, cheerful syllables (only adds a squint-like blink).
    if (speaking && open > 0.85f && t - an.lastPeak > 3.5f && mood in setOf("happy", "laughing", "excited", "playful", "love")) {
        an.lastPeak = t
        if (an.rnd.nextFloat() < 0.35f) an.happyUntil = t + 0.25f
    }

    // Natural blinking (more often while listening), sometimes a double blink.
    if (t >= an.nextBlink) {
        an.blinkStart = t
        an.doubleBlink = an.rnd.nextFloat() < 0.2f
        val gap = if (phase == Phase.LISTENING) 2.2f else 3.2f
        an.nextBlink = t + gap + an.rnd.nextFloat() * 2.6f
    }
    val bt = t - an.blinkStart
    an.eyesClosed = blinkCurve(bt) + if (an.doubleBlink) blinkCurve(bt - 0.24f) else 0f
    if (t < an.happyUntil) an.eyesClosed = 1f

    // Head: gentle idle drift + mood + phase + talking rhythm.
    val moodTilt = when (mood) {
        "shy" -> 1.6f
        "love" -> 1.2f
        "playful" -> -1.1f
        "thinking", "curious" -> -1.3f
        "sad" -> -0.6f
        else -> 0f
    }
    val phaseTilt = when (phase) {
        Phase.LISTENING -> 1.4f
        Phase.THINKING -> -1.2f
        else -> 0f
    }
    val idle = sin(t * 0.83f) * 0.55f + sin(t * 0.31f + 1f) * 0.45f
    val talk = if (speaking) sin(t * 1.9f) * 0.6f * (0.4f + an.energy) else 0f
    an.tilt = an.approach(an.tilt, (idle + moodTilt + phaseTilt + talk).coerceIn(-2.6f, 2.6f), 2.6f, dt)
    val sideTarget = sin(t * 0.47f) * 0.6f + if (speaking) sin(t * 1.3f + 0.7f) * 0.9f * (0.3f + an.energy) else 0f
    an.headX = an.approach(an.headX, sideTarget, 2.2f, dt)
    val nodTarget = when {
        speaking -> 1.2f + an.energy * 2.4f
        phase == Phase.THINKING -> -2.5f
        phase == Phase.LISTENING -> 1.6f
        mood == "sad" -> 2.5f
        else -> sin(t * 0.7f) * 0.8f
    }
    an.nod = an.approach(an.nod, nodTarget, 4f, dt)

    // Hair lags behind the head (spring with a little overshoot).
    an.hairTiltV += ((an.tilt - an.hairTilt) * 55f - an.hairTiltV * 6.5f) * dt
    an.hairTilt += an.hairTiltV * dt
    an.hairXV += ((an.headX - an.hairX) * 55f - an.hairXV * 6.5f) * dt
    an.hairX += an.hairXV * dt
    val nodNow = an.nod + an.kick
    an.hairNodV += ((nodNow - an.hairNod) * 55f - an.hairNodV * 6.5f) * dt
    an.hairNod += an.hairNodV * dt

    // A little hop (spring) for excitement / surprise.
    an.bounceV += (-an.bounce * 200f - an.bounceV * 14f) * dt
    an.bounce += an.bounceV * dt

    // Camera: slow drift, leans in a little when she listens or talks.
    val zoomTarget = 1f + 0.006f * (1f + sin(t * 0.11f)) + when (phase) {
        Phase.LISTENING -> 0.03f
        Phase.SPEAKING -> 0.018f
        Phase.THINKING -> 0.01f
        Phase.IDLE -> 0f
    }
    an.zoom = an.approach(an.zoom, zoomTarget, 1.1f, dt)

    val blushTarget = when (mood) {
        "love" -> 0.6f
        "shy", "embarrassed" -> 0.55f
        else -> 0.0f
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

private fun smooth01(x: Float): Float {
    val v = x.coerceIn(0f, 1f)
    return v * v * (3f - 2f * v)
}

/**
 * One pose, alive: the picture is drawn through a soft mesh so her head tilts and
 * nods, her body breathes and sways, and only her hair swings (a little after her
 * head moves). Blinks and the talking mouth ride on the head.
 */
private fun DrawScope.drawPose(p: PoseArt, an: Animator, am: Float, place: Place) {
    val sp = p.spec
    val t = an.t
    val cw = size.width
    val ch = size.height
    val e = sp.faceUnit
    val s = place.u / e
    val ox = place.x - sp.faceX * s
    val oy = place.y - sp.faceY * s + an.bounce * place.u * 0.0035f
    val w = sp.w
    val h = sp.h

    // Fill above / below the picture (some sheets are shorter than a phone screen).
    val iw = p.image.width
    val ih = p.image.height
    if (oy > 0.5f) {
        drawImage(
            p.image, srcOffset = IntOffset(0, 0), srcSize = IntSize(iw, 2),
            dstOffset = IntOffset(ox.toInt(), 0), dstSize = IntSize(ceil(w * s).toInt() + 1, ceil(oy).toInt() + 2), alpha = am, colorFilter = an.composeFilter,
        )
    }
    val bottom = oy + h * s
    if (bottom < ch) {
        // Continue the picture downwards as a soft mirror of its last part, fading into
        // the dark (no stretched-pixel stripes).
        val band = ch - bottom
        val srcH = min(ih / 4f, band / s).toInt().coerceAtLeast(2)
        withTransform({
            translate(ox, bottom)
            scale(s, -s, Offset.Zero)
        }) {
            drawImage(
                p.image, srcOffset = IntOffset(0, ih - srcH), srcSize = IntSize(iw, srcH),
                dstOffset = IntOffset(0, -srcH), dstSize = IntSize(iw, srcH), alpha = am, colorFilter = an.composeFilter,
            )
        }
        drawRect(
            Brush.verticalGradient(listOf(Color(0xFF15100E).copy(alpha = 0f), Color(0xFF15100E).copy(alpha = 0.97f * am)), startY = bottom, endY = ch),
            topLeft = Offset(0f, bottom), size = androidx.compose.ui.geometry.Size(cw, band + 1f),
        )
    }

    // ---- motion parameters (picture pixels) ----
    val fx = sp.faceX
    val fy = sp.faceY
    val px = fx
    val py = fy + 1.45f * e
    val nodPx = (an.nod + an.kick) * 0.012f * e
    val sidePx = an.headX * 0.03f * e
    val th = an.tilt * (PI.toFloat() / 180f)
    val cs = cos(th)
    val sn = sin(th)
    val hth = an.hairTilt * (PI.toFloat() / 180f)
    val hcs = cos(hth)
    val hsn = sin(hth)
    val hNod = an.hairNod * 0.012f * e
    val hSide = an.hairX * 0.03f * e
    val breath = e * (0.010f * (0.5f + 0.5f * sin(t * 1.45f)) + 0.006f * an.energy)
    val bodySway = e * (0.012f * sin(t * 0.43f) + 0.008f * an.headX)
    val swayAmp = e * (0.028f + 0.03f * an.energy)
    val hairTop = fy + 0.1f * e
    val hairSpan = max(1f, h - hairTop)
    val bodyTop = fy + 2f * e
    val bodySpan = max(1f, h - bodyTop)

    val mx = PoseBank.MESH_X
    val my = PoseBank.MESH_Y
    val v = an.verts
    var k = 0
    for (j in 0..my) {
        val y = h * j / my
        val g = ((y - hairTop) / hairSpan).coerceIn(0f, 1f)
        val below = smooth01((y - hairTop) / (1.2f * e))
        val up = smooth01((h - y) / bodySpan)
        val swayY = swayAmp * g.pow(1.3f) * (sin(t * 1.25f + y / e * 0.9f) + 0.45f * sin(t * 2.05f + y / e * 1.7f + 1f))
        for (i in 0..mx) {
            val x = w * i / mx
            // head weight: 1 on the head, fading out around it
            val ex = (x - fx) / (1.35f * e)
            val ey = (y - (fy - 0.15f * e)) / (1.75f * e)
            val wh = smooth01((1.12f - sqrt(ex * ex + ey * ey)) / 0.3f)
            val rx = x - px
            val ry = y - py
            val hdx = cs * rx - sn * ry + px - x + sidePx
            val hdy = sn * rx + cs * ry + py - y + nodPx
            var dx = wh * hdx
            var dy = wh * hdy
            val hw = p.hair[i + j * (mx + 1)] * below
            if (hw > 0.01f) {
                val ldx = hcs * rx - hsn * ry + px - x + hSide
                val ldy = hsn * rx + hcs * ry + py - y + hNod
                val follow = 1f - 0.55f * g
                dx += (1f - wh) * hw * (ldx * follow + swayY * (0.7f + 0.3f * (if (x < fx) -1f else 1f) * sin(t * 0.7f)))
                dy += (1f - wh) * hw * (ldy * follow)
            }
            dy -= breath * up
            dx += bodySway * up
            if (i == 0 || i == mx) dx = 0f
            if (j == 0 || j == my) dy = 0f
            v[k++] = x + dx
            v[k++] = y + dy
        }
    }

    withTransform({
        translate(ox, oy)
        scale(s, s, Offset.Zero)
    }) {
        drawIntoCanvas { c ->
            an.paint.alpha = (am * 255f).toInt().coerceIn(0, 255)
            c.nativeCanvas.drawBitmapMesh(p.bitmap, mx, my, v, 0, null, 0, an.paint)
        }
        // Face details move exactly like the face in the mesh.
        withTransform({
            translate(sidePx + bodySway, nodPx - breath)
            rotate(an.tilt, Offset(px, py))
        }) {
            val ma = an.mouthAlpha * am
            val cut = p.cut
            if (ma > 0.01f && sp.squash && p.clean != null && cut != null) {
                // Her own drawn mouth, opened and closed with the voice.
                drawImage(p.clean, Offset(sp.cleanX, sp.cleanY), alpha = ma, colorFilter = an.composeFilter)
                val f = if (sp.openMin >= 0.5f) {
                    // talking through a grin: keep the grin, just move it a little
                    sp.openMin + (1f - sp.openMin) * an.mouthOpen
                } else {
                    // Same sound → about the same opening in every pose, but each mouth stays
                    // within what looks natural for how it was drawn (a laughing mouth never
                    // shrinks to a slit, a small "o" never balloons).
                    val drawn = max(4f, cut.height * 0.85f)
                    val big = drawn > e * 0.12f
                    val want = e * (0.045f + 0.16f * an.mouthOpen) / drawn
                    if (big) want.coerceIn(0.3f, 1f) else want.coerceIn(0.6f, 1.5f)
                }
                val sx = 1f + 0.45f * max(0f, f - 1f) + 0.08f * (an.mouthWide - 0.4f)
                withTransform({ scale(sx, f, Offset(sp.mouthX, sp.mouthTop)) }) {
                    drawImage(cut, Offset(sp.cutX, sp.cutY), alpha = ma, colorFilter = an.composeFilter)
                }
            } else if (ma > 0.01f && p.lips != null && sp.lineY != null) {
                // Her lower lip (and chin) really drops: the lips part along her own lip line.
                drawLipsMesh(p, an.mouthOpen * an.mouthAlpha, an.mouthWide, am, an)
            } else if (ma > 0.01f && sp.hasMouth && sp.mouthW > 0f) {
                drawInnerMouth(an.mouthOpen, an.mouthWide, ma, Offset(sp.mouthX, sp.mouthY), sp.mouthRot, sp.mouthW, e)
            }
            // Blush that comes and goes with her mood.
            if (an.blush > 0.02f) {
                for (side in listOf(-1f, 1f)) {
                    val c = Offset(fx + side * 0.62f * e, fy + 0.42f * e)
                    val r = 0.32f * e
                    drawCircle(
                        Brush.radialGradient(listOf(Color(0xFFFF6F8E).copy(alpha = an.blush * 0.55f * am), Color.Transparent), center = c, radius = r),
                        radius = r, center = c,
                    )
                }
            }
            val blink = p.blink
            // A real blink is quick: show it fully closed or not at all (no see-through eyes).
            if (blink != null && an.eyesClosed > 0.45f) drawImage(blink, Offset(sp.blinkX, sp.blinkY), alpha = am, colorFilter = an.composeFilter)
        }
    }
}

/**
 * Mouth that opens like a 2D animation rig: the upper lip stays on her drawn lip
 * line, the lower lip drops (most in the middle, not at the corners) and the chin
 * follows softly through a mesh, fading to nothing before the neck — so nothing
 * below the chin ever moves or tears.
 */
private fun DrawScope.drawLipsMesh(p: PoseArt, open: Float, wide: Float, alpha: Float, an: Animator) {
    val sp = p.spec
    val lb = p.lipsBitmap ?: return
    val line = sp.lineY ?: return
    val lw = lb.width
    val lh = lb.height
    val n = line.size - 1
    // Same opening in every pose (in face units), not tied to how wide her smile is drawn.
    val h = sp.faceUnit * MOUTH_OPEN_MAX * open * (1f - 0.22f * wide)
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
    drawPath(inside, Color(0xFF5A1E26), alpha = alpha, colorFilter = an.composeFilter)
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
    // Lower lip + chin through a mesh: full drop at the lips, none at the bottom edge.
    val nx = LIP_MESH_X
    val ny = LIP_MESH_Y
    val v = an.lipVerts
    var k = 0
    for (j in 0..ny) {
        val yl = lh * j.toFloat() / ny
        for (i in 0..nx) {
            val xl = lw * i.toFloat() / nx
            val lineLocal = lineAt(xl) - sp.lipsY
            val fall = if (yl <= lineLocal) 1f else 1f - smooth01((yl - lineLocal) / max(1f, lh - lineLocal))
            v[k++] = sp.lipsX + xl
            v[k++] = sp.lipsY + yl + shift(xl) * fall
        }
    }
    // Only what lies below her (moved) lower-lip line is drawn.
    val below = Path().apply {
        var x = 0f
        moveTo(sp.lipsX, lineAt(0f) + shift(0f) - 1f)
        while (x <= lw) {
            lineTo(sp.lipsX + x, lineAt(x) + shift(x) - 1f)
            x += 2f
        }
        lineTo(sp.lipsX + lw, sp.lipsY + lh + h + 2f)
        lineTo(sp.lipsX, sp.lipsY + lh + h + 2f)
        close()
    }
    clipPath(below) {
        drawIntoCanvas { c ->
            an.lipPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            c.nativeCanvas.drawBitmapMesh(lb, nx, ny, v, 0, null, 0, an.lipPaint)
        }
    }
}

/**
 * A small opening between her lips, sized to her own smile, so the face keeps
 * the artist's mouth shape and just opens with each syllable.
 */
private fun DrawScope.drawInnerMouth(open: Float, wide: Float, alpha: Float, at: Offset, rot: Float, smileW: Float, unit: Float) {
    val w = min(smileW, unit * 0.45f) * (0.46f + 0.12f * wide) * (0.85f + 0.15f * open)
    val h = unit * MOUTH_OPEN_MAX * open * (1f - 0.3f * wide)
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
private fun DrawScope.drawAtmosphere(an: Animator, phase: Phase, controls: Float) {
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
    // Soft light on her face, gently breathing — makes her look lit, not printed.
    val glow = 0.07f + 0.02f * sin(t * 0.9f)
    drawRect(
        Brush.radialGradient(
            listOf(Color(0xFFFFE6CF).copy(alpha = glow), Color.Transparent),
            center = Offset(cw / 2f, ch * (FACE_Y + 0.04f)), radius = cw * 0.55f,
        ),
    )
    // Light vignette, only as dark as the buttons need.
    val c = controls.coerceIn(0f, 1f)
    drawRect(
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.10f + 0.22f * c), 0.14f to Color.Transparent,
            0.66f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.18f + 0.45f * c),
        ),
    )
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
