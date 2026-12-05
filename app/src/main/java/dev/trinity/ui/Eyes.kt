package dev.trinity.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import dev.trinity.voice.EyeState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.random.Random

/** Target expression for a state. Values are animated with springs, so changes are fluid. */
private data class Expr(
    val open: Float,      // 0 closed .. 1 open
    val scale: Float,     // overall size
    val squash: Float,    // <1 wider/flatter, >1 taller
    val tilt: Float,      // degrees, mirrored on the right eye (sad/angry look)
    val smile: Float,     // 0..1 lower lid curve ("happy eyes")
    val asym: Float,      // -1..1 one eye smaller (confused)
    val glow: Float,      // brightness multiplier
    val gazeY: Float,     // -1 up .. 1 down
)

private fun exprFor(s: EyeState) = when (s) {
    EyeState.SLEEPING -> Expr(0.06f, 0.92f, 1f, 0f, 0f, 0f, 0.35f, 0.4f)
    EyeState.IDLE -> Expr(1f, 1f, 1f, 0f, 0f, 0f, 0.85f, 0f)
    EyeState.AWAKENING -> Expr(1f, 1.12f, 1.05f, 0f, 0f, 0f, 1.1f, -0.1f)
    EyeState.LISTENING -> Expr(1f, 1.08f, 1.04f, 0f, 0f, 0f, 1f, 0f)
    EyeState.UNDERSTANDING -> Expr(0.75f, 1f, 0.95f, -4f, 0f, 0f, 0.95f, -0.2f)
    EyeState.THINKING -> Expr(0.62f, 0.96f, 0.92f, 6f, 0f, 0.25f, 0.9f, -0.55f)
    EyeState.SPEAKING -> Expr(0.92f, 1f, 1f, 0f, 0.15f, 0f, 1f, 0f)
    EyeState.HAPPY -> Expr(0.9f, 1.02f, 0.9f, 0f, 1f, 0f, 1.05f, 0f)
    EyeState.CONFUSED -> Expr(0.8f, 0.98f, 1f, 10f, 0f, 0.6f, 0.9f, 0f)
    EyeState.ERROR -> Expr(0.55f, 0.95f, 0.9f, -12f, 0f, 0f, 0.9f, 0.1f)
    EyeState.MUTED -> Expr(0.18f, 0.9f, 1f, 0f, 0f, 0f, 0.4f, 0.3f)
    EyeState.DISCONNECTED -> Expr(0.45f, 0.9f, 1f, -6f, 0f, 0.1f, 0.45f, 0.4f)
}

/**
 * Trinity's face: two glowing, abstract eyes on deep black - inspired by, not copied from, EVE.
 * They blink at random intervals, drift their gaze (stylised, no speaker localisation), breathe in
 * standby, react to the real microphone level while listening and to the real TTS output level
 * while speaking.
 */
@Composable
fun Eyes(
    state: EyeState,
    level: Float,
    color: Color,
    modifier: Modifier = Modifier,
    brightness: Float = 1f,
    speed: Float = 1f,
    shape: String = "soft",
    dim: Boolean = false,
) {
    val e = exprFor(state)
    val sp = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessLow * speed.coerceIn(0.3f, 3f))
    val open by animateFloatAsState(e.open, sp, label = "open")
    val scale by animateFloatAsState(e.scale, sp, label = "scale")
    val squash by animateFloatAsState(e.squash, sp, label = "squash")
    val tilt by animateFloatAsState(e.tilt, sp, label = "tilt")
    val smile by animateFloatAsState(e.smile, sp, label = "smile")
    val asym by animateFloatAsState(e.asym, sp, label = "asym")
    val glow by animateFloatAsState(e.glow * (if (dim) 0.35f else 1f), tween(500), label = "glow")
    val gazeYBase by animateFloatAsState(e.gazeY, sp, label = "gazeY")
    val lvl by animateFloatAsState(level, tween(60, easing = LinearEasing), label = "level")
    val tint = when (state) {
        EyeState.ERROR -> Color(0xFFFF5A5A)
        EyeState.DISCONNECTED, EyeState.MUTED -> Color(0xFF8A9BA8)
        else -> color
    }
    val c by animateColorAsState(tint, tween(400), label = "color")

    // blinking
    val blink = remember { Animatable(1f) }
    LaunchedEffect(state, speed) {
        if (state == EyeState.SLEEPING || state == EyeState.MUTED) return@LaunchedEffect
        while (true) {
            delay((Random.nextLong(2200, 6500) / speed).toLong())
            blink.animateTo(0.05f, tween((70 / speed).toInt(), easing = FastOutSlowInEasing))
            blink.animateTo(1f, tween((120 / speed).toInt(), easing = FastOutSlowInEasing))
            if (Random.nextFloat() < 0.18f) { // occasional double blink
                delay(90)
                blink.animateTo(0.05f, tween(70)); blink.animateTo(1f, tween(120))
            }
        }
    }
    // gaze drift (stylised)
    val gx = remember { Animatable(0f) }
    val gy = remember { Animatable(0f) }
    LaunchedEffect(state, speed) {
        while (true) {
            val calm = state == EyeState.LISTENING || state == EyeState.SPEAKING || state == EyeState.SLEEPING
            val tx = if (calm) Random.nextFloat() * 0.2f - 0.1f else Random.nextFloat() * 0.9f - 0.45f
            val ty = if (calm) 0f else Random.nextFloat() * 0.4f - 0.2f
            val d = (Random.nextLong(450, 900) / speed).toInt()
            coroutineScope {
                launch { gx.animateTo(tx, tween(d, easing = FastOutSlowInEasing)) }
                launch { gy.animateTo(ty, tween(d, easing = FastOutSlowInEasing)) }
            }
            delay((Random.nextLong(1400, 4200) / speed).toLong())
        }
    }
    // breathing / thinking shimmer
    val inf = rememberInfiniteTransition(label = "inf")
    val breath by inf.animateFloat(0f, 1f, infiniteRepeatable(tween((3600 / speed).toInt(), easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val scan by inf.animateFloat(-1f, 1f, infiniteRepeatable(tween((1400 / speed).toInt(), easing = LinearEasing), RepeatMode.Reverse), label = "scan")

    Canvas(modifier) {
        val landscape = size.width > size.height
        val baseW = if (landscape) min(size.width * 0.22f, size.height * 0.42f) else min(size.width * 0.3f, size.height * 0.2f)
        val ratio = when (shape) { "round" -> 1.0f; "narrow" -> 0.62f; else -> 1.28f }
        val live = when (state) {
            EyeState.SPEAKING -> lvl * 0.16f
            EyeState.LISTENING -> lvl * 0.10f
            EyeState.SLEEPING -> breath * 0.04f
            else -> breath * 0.015f
        }
        val w = baseW * scale * (1f + live * 0.4f) / squash.coerceAtLeast(0.6f)
        val h = baseW * ratio * scale * squash * (1f + live)
        val gap = baseW * (if (landscape) 0.62f else 0.48f)
        val cx = size.width / 2f
        val cy = size.height / 2f
        val thinking = state == EyeState.THINKING || state == EyeState.UNDERSTANDING
        val gazeX = (if (thinking) scan * 0.35f else gx.value) * baseW * 0.35f
        val gazeY = (gy.value + gazeYBase) * baseW * 0.3f
        val openness = (open * blink.value).coerceIn(0.03f, 1f)
        val alpha = (glow * brightness).coerceIn(0.05f, 1.2f)
        for (side in listOf(-1, 1)) {
            val sizeMul = 1f - (if (side == 1) asym.coerceAtLeast(0f) else (-asym).coerceAtLeast(0f)) * 0.25f
            val ex = cx + side * (gap / 2f + w / 2f) + gazeX
            val ey = cy + gazeY
            drawEye(Offset(ex, ey), w * sizeMul, h * sizeMul, openness, tilt * side, smile, c, alpha, shape)
        }
    }
}

private fun DrawScope.drawEye(center: Offset, w: Float, h: Float, open: Float, tiltDeg: Float, smile: Float, color: Color, alpha: Float, shape: String) {
    val visibleH = (h * open).coerceAtLeast(h * 0.04f)
    val rect = Rect(center.x - w / 2, center.y - visibleH / 2, center.x + w / 2, center.y + visibleH / 2)
    val radius = when (shape) { "narrow" -> min(w, visibleH) * 0.45f; else -> min(w, visibleH) / 2f }
    val eyePath = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(radius, radius))) }
    // the "happy" lower lid: an ellipse cut out of the bottom of the eye
    val cut = Path().apply {
        if (smile > 0.01f) {
            val ch = h * 0.9f
            val top = center.y + visibleH / 2 - visibleH * 0.55f * smile
            addOval(Rect(center.x - w * 0.75f, top, center.x + w * 0.75f, top + ch))
        }
    }
    val shapePath = if (smile > 0.01f) Path().apply { op(eyePath, cut, androidx.compose.ui.graphics.PathOperation.Difference) } else eyePath
    rotate(tiltDeg, center) {
        // outer glow (real blur), then core, then a soft inner highlight
        drawIntoCanvas { canvas ->
            val p = Paint().apply { this.color = color.copy(alpha = (0.55f * alpha).coerceIn(0f, 1f)) }
            p.asFrameworkPaint().apply {
                isAntiAlias = true
                maskFilter = BlurMaskFilter(min(w, h) * 0.28f, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawPath(shapePath, p)
        }
        drawPath(shapePath, color.copy(alpha = (0.95f * alpha).coerceIn(0f, 1f)))
        clipPath(shapePath) {
            drawOval(
                Color.White.copy(alpha = (0.22f * alpha).coerceIn(0f, 1f)),
                topLeft = Offset(center.x - w * 0.28f, center.y - visibleH * 0.42f),
                size = Size(w * 0.32f, visibleH * 0.28f),
            )
        }
    }
}
