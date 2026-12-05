package dev.trinity.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import dev.trinity.voice.EyeState
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Trinity's face: two glowing, abstract eyes on deep black - inspired by, not copied from, EVE.
 *
 * All motion lives in [FaceController] (springs, blinks, gaze, touch reactions, voice loudness);
 * this composable only runs the frame loop and draws. The loop writes one frame counter that is
 * read inside the draw lambda, so a new frame invalidates the draw phase only - nothing recomposes.
 * The caller owns [face] to feed it touch input and the live audio levels.
 */
@Composable
fun Eyes(
    face: FaceController,
    state: EyeState,
    color: Color,
    modifier: Modifier = Modifier,
    brightness: Float = 1f,
    speed: Float = 1f,
    shape: String = "soft",
    dim: Boolean = false,
) {
    SideEffect { face.state = state; face.speed = speed; face.dim = dim }
    val renderer = remember { EyeRenderer() }
    val tick = remember { mutableIntStateOf(0) }
    LaunchedEffect(face) {
        var last = 0L
        // one lambda for the lifetime of the loop: no allocation per frame on our side
        val onFrame: (Long) -> Unit = { now ->
            val dt = if (last == 0L) 0f else (now - last) / 1_000_000_000f
            last = now
            if (face.update(dt)) tick.intValue++
        }
        while (true) withFrameNanos(onFrame)
    }
    val argb = color.toArgb()
    Canvas(modifier) {
        if (tick.intValue < 0) return@Canvas // reading the counter subscribes the draw phase to new frames
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, face, argb, brightness, shape) }
    }
}

/** Stand-alone eyes without touch (onboarding, previews): the face drives itself from [state] and [level]. */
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
    val face = remember { FaceController() }
    SideEffect { face.micLevel = level; face.ttsLevel = level }
    Eyes(face, state, color, modifier, brightness, speed, shape, dim)
}

/**
 * Draws the face from a [FaceController] into one canvas. Every object is created once and reused.
 *
 * The glow is the expensive part of this look. Blurring two large shapes at full resolution every
 * frame is too much for a mid-range phone (and not available at all on a hardware canvas before
 * Android 9), so the glow is drawn blurred into a small software bitmap (about 1/8 of the screen)
 * and stretched over the canvas with bilinear filtering: a blur has no fine detail to lose, the
 * cost is constant and tiny, and it looks the same on every Android version. The crisp eye shapes
 * are then drawn on top by the GPU.
 */
internal class EyeRenderer {
    private val layout = FaceLayout()
    private val shape = Path()
    private val cut = Path()
    private val full = arrayOf(Path(), Path())
    private val low = arrayOf(Path(), Path())
    private val matrix = Matrix()
    private val dst = RectF()
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var glowBitmap: Bitmap? = null
    private var glowCanvas: android.graphics.Canvas? = null
    private var glowScale = 1f
    private var blurRadius = 0f

    // per-eye geometry of the current frame, kept for the highlight
    private val ex = FloatArray(2)
    private val ey = FloatArray(2)
    private val ew = FloatArray(2)
    private val evh = FloatArray(2)

    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, face: FaceController, userColor: Int, brightness: Float, shapeName: String) {
        if (width < 2f || height < 2f) return
        layout.set(width, height, shapeName)
        ensureGlow(width, height)
        val alpha = (face.glow * brightness).coerceIn(0.05f, 1.2f)
        val rgb = mix(mix(userColor, GREY_TINT, face.greyMix), ERROR_TINT, face.errorMix)
        corePaint.color = withAlpha(rgb, 0.95f * alpha)
        glowPaint.color = withAlpha(rgb, 0.55f * alpha)
        buildEye(0, face)
        buildEye(1, face)

        val bitmap = glowBitmap
        val soft = glowCanvas
        if (bitmap != null && soft != null) {
            bitmap.eraseColor(0)
            soft.drawPath(low[0], glowPaint)
            soft.drawPath(low[1], glowPaint)
            canvas.drawBitmap(bitmap, null, dst, bitmapPaint)
        }
        canvas.drawPath(full[0], corePaint)
        canvas.drawPath(full[1], corePaint)
        drawHighlight(canvas, 0, face, alpha)
        drawHighlight(canvas, 1, face, alpha)
    }

    private fun ensureGlow(width: Float, height: Float) {
        val s = min(1f, GLOW_LONG_SIDE / max(width, height))
        val bw = max(1, ceil(width * s).toInt())
        val bh = max(1, ceil(height * s).toInt())
        val current = glowBitmap
        if (current == null || current.width != bw || current.height != bh) {
            // The old bitmap may still be referenced by the last recorded frame: leave it to the GC.
            val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            glowBitmap = bitmap
            glowCanvas = android.graphics.Canvas(bitmap)
            glowScale = s
            dst.set(0f, 0f, bw / s, bh / s)
        }
        val r = max(1f, layout.baseW * 0.28f * glowScale)
        if (abs(r - blurRadius) > 0.25f) {
            blurRadius = r
            glowPaint.maskFilter = BlurMaskFilter(r, BlurMaskFilter.Blur.NORMAL)
        }
    }

    /** Builds eye [i] as a path in screen pixels ([full]) and in glow-bitmap pixels ([low]). */
    private fun buildEye(i: Int, face: FaceController) {
        val side = if (i == 0) -1f else 1f
        val unit = layout.baseW
        val w = unit * face.eyeW[i]
        val h = unit * layout.ratio * face.eyeH[i]
        val x = layout.cx + side * (layout.gap / 2f + w / 2f) + face.eyeX[i] * unit
        val y = layout.cy + face.eyeY[i] * unit
        val vh = max(h * face.eyeOpen[i], h * 0.04f)
        val top = y - vh / 2f
        val bottom = y + vh / 2f
        val radius = min(w, vh) * (if (layout.narrow) 0.45f else 0.5f)
        shape.rewind()
        shape.addRoundRect(x - w / 2f, top, x + w / 2f, bottom, radius, radius, Path.Direction.CW)

        // the "happy" lower lid: an ellipse cut out of the bottom of the eye; at full smile only an arch is left ( ^ )
        val smile = face.smile
        if (smile > 0.01f) {
            val cutTop = bottom - vh * SMILE_CUT * smile
            cut.rewind()
            cut.addOval(x - w * 0.75f, cutTop, x + w * 0.75f, cutTop + h * 0.9f, Path.Direction.CW)
            shape.op(cut, Path.Op.DIFFERENCE)
        }
        // the upper lid: a straight, possibly slanted edge cutting off the top (stern, sulking, hurt)
        val lid = face.eyeLid[i]
        if (lid > 0.01f) {
            val a = face.eyeSlant[i] * DEG
            val ca = cos(a)
            val sa = sin(a)
            val edgeY = top + vh * lid
            val far = w * 1.5f
            val up = h * 2f + w
            val x1 = x - far * ca
            val y1 = edgeY - far * sa
            val x2 = x + far * ca
            val y2 = edgeY + far * sa
            cut.rewind()
            cut.moveTo(x1, y1)
            cut.lineTo(x2, y2)
            cut.lineTo(x2 + sa * up, y2 - ca * up)
            cut.lineTo(x1 + sa * up, y1 - ca * up)
            cut.close()
            shape.op(cut, Path.Op.DIFFERENCE)
        }

        matrix.setRotate(face.eyeTilt[i], x, y)
        matrix.postRotate(face.faceRot, layout.cx, layout.cy)
        shape.transform(matrix, full[i])
        matrix.postScale(glowScale, glowScale)
        shape.transform(matrix, low[i])
        ex[i] = x; ey[i] = y; ew[i] = w; evh[i] = vh
    }

    /** The soft white reflection in the upper left of each eye; hidden where a lid would cover it. */
    private fun drawHighlight(canvas: android.graphics.Canvas, i: Int, face: FaceController, alpha: Float) {
        val lidFade = 1f - ((face.eyeLid[i] - 0.02f) / 0.13f).coerceIn(0f, 1f)
        val a = 0.22f * alpha * (1f - 0.6f * face.smile) * lidFade
        if (a < 0.01f) return
        highlightPaint.color = withAlpha(0xFFFFFF, a)
        val x = ex[i]
        val y = ey[i]
        val w = ew[i]
        val vh = evh[i]
        canvas.save()
        canvas.rotate(face.faceRot, layout.cx, layout.cy)
        canvas.rotate(face.eyeTilt[i], x, y)
        canvas.drawOval(x - w * 0.28f, y - vh * 0.42f, x + w * 0.04f, y - vh * 0.14f, highlightPaint)
        canvas.restore()
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        if (t <= 0.002f) return a
        if (t >= 0.998f) return b
        val r = channel(a shr 16, b shr 16, t)
        val g = channel(a shr 8, b shr 8, t)
        val bl = channel(a, b, t)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    private fun channel(a: Int, b: Int, t: Float): Int {
        val x = a and 0xFF
        return (x + ((b and 0xFF) - x) * t + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun withAlpha(rgb: Int, alpha: Float): Int =
        (rgb and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24)

    private companion object {
        const val GLOW_LONG_SIDE = 288f
        const val SMILE_CUT = 0.7f
        const val DEG = 0.017453292f
        const val ERROR_TINT = 0xFFFF5A5A.toInt()
        const val GREY_TINT = 0xFF8A9BA8.toInt()
    }
}
