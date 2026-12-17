package dev.trinity.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.trinity.timers.TimerItem
import dev.trinity.timers.TimerText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * Timer views on the face: Poster (portrait), Split (landscape) and Orbit (clock standby).
 *
 * Design, tokens and rules: style.md, "Timer views". Every number below is listed there. The
 * arithmetic in [timerPlan] is the same as plan() in docs/timer-concepts/preview.js, and
 * TimerPlanTest pins the numbers both must produce.
 */

internal enum class TimerView { POSTER, ORBIT, SPLIT }

internal enum class TimerPhase { RUNNING, PAUSED, RINGING }

/** Sizes in dp and type in sp for one device class. */
internal data class TimerScale(
    val inset: Int, val valueMax: Int, val valueMin: Int, val alert: Int, val alertMin: Int, val caption: Int,
    val label: Int, val row: Int, val rowHeight: Int, val meta: Int, val button: Int, val stopHeight: Int,
    val measure: Int, val progress: Int, val stroke: Int, val clock: Int,
)

internal val PhoneScale = TimerScale(
    inset = 16, valueMax = 144, valueMin = 72, alert = 72, alertMin = 32, caption = 14, label = 20, row = 24,
    rowHeight = 36, meta = 14, button = 20, stopHeight = 64, measure = 320, progress = 6, stroke = 8, clock = 56,
)

/** Used when the shorter side of the window is at least 600 dp. */
internal val TabletScale = TimerScale(
    inset = 32, valueMax = 208, valueMin = 120, alert = 112, alertMin = 48, caption = 20, label = 28, row = 36,
    rowHeight = 52, meta = 20, button = 28, stopHeight = 80, measure = 480, progress = 8, stroke = 12, clock = 96,
)

@Suppress("ConstPropertyName") // names match the tokens in style.md and preview.js
internal object TimerMetrics {
    const val gap = 4f
    const val group = 12f
    const val column = 12f
    const val reserve = 32f
    const val captionReserve = 96f
    const val lineText = 1.3f
    const val lineAlert = 1.1f
    const val clockIdle = 88f
    const val mic = 8f
    const val micBottom = 14f
    const val haloOffset = 4f
    const val haloWidth = 2f
    const val digitEm = 0.58f
    const val colonEm = 0.27f
    const val letterEm = 0.56f
    const val digitHeight = 0.711f
    const val dpMm = 0.15875f
    const val glow = 0.22f
    const val dialChord = 0.8f
    const val dialValue = 0.34f
    const val dialShare = 0.72f
    const val dialLabel = 0.62f
    const val ledger = 1.5f
    const val alertSplit = 0.5f
    const val fontScaleMax = 1.3f
    const val driftX = 12f
    const val driftY = 9f
}

private const val RADIUS_STOP = 16
private const val TRACK_CAPTION = 0.12f
private const val PAUSE_BAR = 0.18f
private const val PAUSE_WIDTH = 0.5f
private const val PAUSE_HEIGHT = 0.72f
private const val ENTER_MS = 160
private const val PULSE_MS = 1600
private const val PULSE_LOW = 0.45f
private val EnterEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** The timer palette is independent of the user's eye colour. */
internal class TimerPalette(
    val ink: Color, val muted: Color, val line: Color, val progress: Color, val alert: Color, val onAlert: Color,
)

internal val TimerNormal = TimerPalette(
    ink = Color(0xFFE6EEF3), muted = Color(0xFFA7BBC8), line = Color(0xFF293743),
    progress = Color(0xFF5EE7FF), alert = Color(0xFFFFC857), onAlert = Color(0xFF000000),
)

/** Night mode (22-7 h). Every text pair still clears WCAG AA, see the contrast table in style.md. */
internal val TimerDim = TimerPalette(
    ink = Color(0xFF879CA7), muted = Color(0xFF758B98), line = Color(0xFF26323B),
    progress = Color(0xFF5F9BA8), alert = Color(0xFFB09764), onAlert = Color(0xFF000000),
)

internal class Box4(val x: Float, val y: Float, val w: Float, val h: Float)

/** What the board shows: the leading item, its state, the hero text and what waits behind it. */
internal class TimerScene(
    val lead: TimerItem, val phase: TimerPhase, val text: String, val timeLike: Boolean,
    val leftMs: Long, val rest: List<TimerItem>,
)

/** Where everything sits, in dp from the top left of the window. */
internal class TimerPlan(
    val face: Box4, val board: Box4, val stop: Box4?, val dial: Box4?, val valueSize: Float, val lines: Int,
    val rows: Int, val clockRows: Int, val hidden: Int,
)

/** "03:42", from one hour "1:03:42". Rounded up, never negative, fixed width below an hour. */
internal fun clockLeft(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 999) / 1000
    val h = s / 3600
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, s % 3600 / 60, s % 60)
    else String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
}

/** Running countdowns by due time, then paused ones, then alarms and reminders by time. */
internal fun timerQueue(items: List<TimerItem>, pausedLeft: Map<String, Long> = emptyMap()): List<TimerItem> {
    val timers = items.filter { it.kind == "timer" }
    return timers.filter { it.id !in pausedLeft }.sortedBy { it.fireAt } +
        timers.filter { it.id in pausedLeft }.sortedBy { pausedLeft[it.id] } +
        items.filter { it.kind != "timer" }.sortedBy { it.fireAt }
}

/**
 * The scene for the board, or null when nothing counts down or rings (then the face stays the
 * face and shows [timerQuietLine]). A running countdown leads, a paused one only when nothing
 * else runs; alarms and reminders never lead. [pausedLeft] maps a paused timer to its remaining
 * time; TimerManager cannot pause yet, so callers pass nothing until it can.
 */
internal fun timerScene(
    items: List<TimerItem>, ringing: TimerItem?, now: Long, de: Boolean, pausedLeft: Map<String, Long> = emptyMap(),
): TimerScene? {
    val queue = timerQueue(items.filter { it.id != ringing?.id }, pausedLeft)
    if (ringing != null) {
        val text = when (ringing.kind) {
            "timer" -> if (de) "Zeit ist um" else "Time’s up"
            "alarm" -> SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(ringing.fireAt))
            else -> ringing.label.ifBlank { if (de) "Erinnerung" else "Reminder" }
        }
        return TimerScene(ringing, TimerPhase.RINGING, text, ringing.kind == "alarm", 0L, queue)
    }
    val lead = queue.firstOrNull()?.takeIf { it.kind == "timer" } ?: return null
    val paused = pausedLeft[lead.id]
    val left = paused ?: (lead.fireAt - now).coerceAtLeast(0)
    return TimerScene(lead, if (paused != null) TimerPhase.PAUSED else TimerPhase.RUNNING, clockLeft(left), true, left, queue.drop(1))
}

internal fun timerKind(kind: String, de: Boolean) = when (kind) {
    "timer" -> "Timer"
    "alarm" -> if (de) "Wecker" else "Alarm"
    else -> if (de) "Erinnerung" else "Reminder"
}

/** "19:30" today, otherwise "Tue 19:30". */
internal fun timerWhen(item: TimerItem, now: Long, de: Boolean): String =
    SimpleDateFormat(if (TimerText.daysBetween(now, item.fireAt) == 0) "HH:mm" else "EEE HH:mm", if (de) Locale.GERMAN else Locale.ENGLISH)
        .format(Date(item.fireAt))

/** The one quiet line while only alarms and reminders are set: "Reminder · Tue 19:30 · Put the bins out  +1 more". */
internal fun timerQuietLine(items: List<TimerItem>, now: Long, de: Boolean): String {
    val queue = timerQueue(items)
    val first = queue.firstOrNull() ?: return ""
    val more = queue.size - 1
    return timerKind(first.kind, de) + " · " + timerWhen(first, now, de) +
        (if (first.label.isNotBlank()) " · ${first.label}" else "") +
        (if (more > 0) "  " + moreText(more, de) else "")
}

private fun moreText(count: Int, de: Boolean) = if (de) "+$count weitere" else "+$count more"

internal fun eyeRatio(shape: String) = when (shape) { "round" -> 1.0f; "narrow" -> 0.62f; else -> 1.28f }

/** Share of the window the eyes (in clock standby: the clock) keep: left, top, right, bottom. */
internal fun eyeFrame(view: TimerView, portrait: Boolean): FloatArray = when (view) {
    TimerView.POSTER -> if (portrait) floatArrayOf(0f, 0f, 1f, 1f) else floatArrayOf(0f, 0.46f, 1f, 1f)
    TimerView.SPLIT -> if (portrait) floatArrayOf(0f, 0f, 1f, 0.46f) else floatArrayOf(0f, 0f, 0.44f, 1f)
    TimerView.ORBIT -> if (portrait) floatArrayOf(0f, 0f, 1f, 0.4f) else floatArrayOf(0f, 0f, 0.44f, 1f)
}

internal fun maxRows(view: TimerView, portrait: Boolean): Int = when (view) {
    TimerView.POSTER -> if (portrait) 2 else 0
    TimerView.SPLIT -> 3
    TimerView.ORBIT -> if (portrait) 2 else 4
}

/** Advance width of a hero text in em: tabular digits, colons, anything else as an average letter. */
internal fun valueEm(text: String): Float {
    var em = 0f
    for (c in text) em += when { c in '0'..'9' -> TimerMetrics.digitEm; c == ':' -> TimerMetrics.colonEm; else -> TimerMetrics.letterEm }
    return em
}

internal fun fitValue(text: String, width: Float, height: Float, limit: Float): Float =
    max(1f, floor(min(limit, min(width / valueEm(text), height))))

/**
 * Lays out one view for a window of [width] x [height] dp. [safe] are the safe-area insets (left,
 * top, right, bottom), [bottomReserve] is what stays free above the bottom edge (microphone dot or
 * a spoken caption) and [textScale] the capped system font scale for everything but the value.
 */
internal fun timerPlan(
    view: TimerView, scale: TimerScale, width: Float, height: Float, scene: TimerScene,
    clockStandby: Boolean = false, eyeRatio: Float = 1.28f, safe: FloatArray = FloatArray(4),
    bottomReserve: Float = TimerMetrics.reserve, textScale: Float = 1f,
): TimerPlan {
    val m = TimerMetrics
    val portrait = height >= width
    val ringing = scene.phase == TimerPhase.RINGING
    val left = scale.inset + safe[0]
    val top = scale.inset + safe[1]
    val right = scale.inset + safe[2]
    val bottom = scale.inset + safe[3]
    fun line(size: Int) = size * m.lineText * textScale

    var f = eyeFrame(view, portrait)
    // Poster in landscape has no room below the eyes: while ringing they share their band with Stop.
    if (view == TimerView.POSTER && !portrait && ringing) f = floatArrayOf(f[0], f[1], m.alertSplit, f[3])
    val face = Box4(f[0] * width, f[1] * height, (f[2] - f[0]) * width, (f[3] - f[1]) * height)
    // FaceLayout.set(): the eye width inside its frame.
    val eyeW = max(1f, if (face.w > face.h) min(face.w * 0.22f, face.h * 0.42f) else min(face.w * 0.3f, face.h * 0.2f))
    val eyesTop = face.y + face.h / 2f - eyeW * eyeRatio / 2f - eyeW * m.glow
    val others = scene.rest.size
    val stopH = scale.stopHeight.toFloat()

    val board: Box4
    var stop: Box4? = null
    if (view == TimerView.POSTER) {
        board = Box4(left, top, width - left - right, (if (portrait) eyesTop else face.y) - top)
        if (ringing) {
            val free = if (portrait) width - left - right else width - face.w - m.column - right
            val w = min(scale.measure.toFloat(), free)
            stop = if (portrait) Box4((width - w) / 2f, height - bottomReserve - bottom - stopH, w, stopH)
            else Box4(face.w + m.column + (free - w) / 2f, face.y + (face.h - stopH) / 2f, w, stopH)
        }
    } else {
        board = if (portrait) Box4(left, face.h, width - left - right, height - face.h - bottomReserve - safe[3])
        else Box4(face.w + m.column, top, width - face.w - m.column - right, height - top - bottomReserve - safe[3])
        if (ringing) {
            val w = min(board.w, scale.measure * (if (view == TimerView.SPLIT) m.ledger else 1f))
            stop = Box4(if (view == TimerView.SPLIT) board.x else board.x + (board.w - w) / 2f, board.y + board.h - stopH, w, stopH)
        }
    }
    val inside = if (stop != null && view != TimerView.POSTER) m.group + stopH else 0f
    val metaLine = m.gap + line(scale.meta)
    val waiting = if (ringing && others > 0) metaLine else 0f
    var lines = 1
    var rows = 0
    var clockRows = 0
    var dial: Box4? = null
    val valueSize: Float
    val spare: Float // height left under the hero for queue rows

    if (view == TimerView.ORBIT) {
        val d = floor(min(min(board.w, board.h - inside - waiting), if (portrait) board.h * m.dialShare else Float.MAX_VALUE))
        dial = Box4(board.x + (board.w - d) / 2f, if (portrait || ringing) board.y else board.y + (board.h - d) / 2f, d, d)
        if (scene.timeLike) {
            valueSize = fitValue(scene.text, d * m.dialChord, d * m.dialValue, scale.valueMax.toFloat())
        } else {
            val em = valueEm(scene.text)
            val chord = d * m.dialChord
            lines = if (em * scale.alert <= chord) 1 else 2
            valueSize = floor(min(scale.alert.toFloat(), min(chord * lines / em, d * m.dialValue / (m.lineAlert * lines))).coerceIn(scale.alertMin.toFloat(), scale.alert.toFloat()))
        }
        spare = board.h - d
        if (!ringing && portrait) rows = floor((spare - m.group) / scale.rowHeight).toInt().coerceIn(0, min(others, maxRows(view, true)))
        if (!ringing && !portrait && clockStandby) {
            clockRows = floor((face.h - top - bottom - line(scale.clock) - m.group) / scale.rowHeight).toInt().coerceIn(0, min(others, maxRows(view, false)))
        }
    } else {
        // A paused countdown trades emphasis: the caption grows to label size and takes the ink.
        val caption = if (scene.phase == TimerPhase.PAUSED) scale.label else scale.caption
        val head = line(caption) + m.gap + (if (ringing) 0f else 2 * m.gap + scale.progress) + m.gap + line(scale.label)
        val room = board.h - head - inside - waiting
        val heroHeight: Float
        if (scene.timeLike) {
            val lineHeight = if (ringing) m.lineAlert else 1f
            valueSize = fitValue(scene.text, board.w, room / lineHeight, scale.valueMax.toFloat())
            heroHeight = valueSize * lineHeight
        } else {
            // Words: the alert size when it fits on one line, otherwise two lines, never below alertMin.
            val em = valueEm(scene.text)
            lines = if (em * scale.alert <= board.w) 1 else 2
            valueSize = floor(min(scale.alert.toFloat(), min(board.w * lines / em, room / (m.lineAlert * lines))).coerceIn(scale.alertMin.toFloat(), scale.alert.toFloat()))
            heroHeight = valueSize * m.lineAlert * lines
        }
        spare = board.h - head - heroHeight - inside - waiting
        if (!ringing) rows = floor((spare - m.group) / scale.rowHeight).toInt().coerceIn(0, min(others, maxRows(view, portrait)))
    }
    var hidden = others - rows - clockRows
    // Keep room for the "+N more" line when not every item fits.
    if (rows > 0 && hidden > 0 && spare - m.group - rows * scale.rowHeight < metaLine) { rows--; hidden++ }
    return TimerPlan(face, board, stop, dial, valueSize, lines, rows, clockRows, hidden)
}

/** True when the system animation scale is 0 ("remove animations"): no fade, no pulse, the eye frame snaps. */
internal fun reducedMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** The pulse as a state that is only read while drawing, so a new frame never recomposes the board. */
@Composable
private fun alertPulse(): State<Float> = rememberInfiniteTransition(label = "timerAlert").animateFloat(
    1f, PULSE_LOW, infiniteRepeatable(tween(PULSE_MS / 2, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "timerAlertAlpha",
)

/** One line of board text. [size] is in dp so the layout arithmetic holds at any system font scale. */
@Composable
private fun BoardText(
    text: String, size: Float, color: Color, weight: FontWeight, modifier: Modifier = Modifier,
    lineHeight: Float = TimerMetrics.lineText, maxLines: Int = 1, tracking: Float = 0f, align: TextAlign = TextAlign.Start,
) {
    val fontSize = with(LocalDensity.current) { size.dp.toSp() }
    Text(
        text, modifier, color = color, fontSize = fontSize, fontWeight = weight, letterSpacing = tracking.em, textAlign = align,
        lineHeight = fontSize * lineHeight, overflow = TextOverflow.Ellipsis, softWrap = maxLines > 1, maxLines = maxLines,
        style = TextStyle(fontFeatureSettings = "tnum"),
    )
}

/** Two bars of cap height: the pause mark, drawn so it needs no icon font or asset. */
@Composable
private fun PauseMark(size: Float, color: Color) {
    Canvas(Modifier.padding(end = (size * PAUSE_WIDTH).dp).size((size * PAUSE_WIDTH).dp, (size * PAUSE_HEIGHT).dp)) {
        val bar = this.size.width * (PAUSE_BAR / PAUSE_WIDTH)
        drawRect(color, size = Size(bar, this.size.height))
        drawRect(color, topLeft = Offset(this.size.width - bar, 0f), size = Size(bar, this.size.height))
    }
}

@Composable
private fun QueueRows(
    items: List<TimerItem>, count: Int, width: Float, scale: TimerScale, palette: TimerPalette, now: Long, de: Boolean,
    textScale: Float, pausedLeft: Map<String, Long>,
) {
    if (count <= 0) return
    Column(Modifier.padding(top = (TimerMetrics.group - TimerMetrics.gap).dp).width(width.dp)) {
        items.take(count).forEach { item ->
            val paused = pausedLeft[item.id]
            val running = item.kind == "timer" && paused == null
            Row(
                Modifier.fillMaxWidth().height(scale.rowHeight.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TimerMetrics.column.dp),
            ) {
                BoardText(item.label.ifBlank { timerKind(item.kind, de) }, scale.row * textScale, palette.muted, FontWeight.Normal, Modifier.weight(1f))
                if (paused != null) PauseMark(scale.row * textScale, palette.muted)
                BoardText(
                    if (item.kind == "timer") clockLeft(paused ?: (item.fireAt - now)) else timerWhen(item, now, de),
                    scale.row * textScale, if (running) palette.ink else palette.muted, if (running) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * Draws one planned view over the face. Place it in a Box that fills the window; every part is
 * positioned with absolute offsets from [plan]. [clock] is the standby clock text when the eyes
 * are hidden (clock standby), else null. [animate] is false at night and for reduced motion.
 */
@Composable
internal fun TimerBoard(
    view: TimerView, plan: TimerPlan, scene: TimerScene, scale: TimerScale, palette: TimerPalette, now: Long, de: Boolean,
    textScale: Float, animate: Boolean, clock: String?, pausedLeft: Map<String, Long> = emptyMap(), onStop: () -> Unit,
) {
    val m = TimerMetrics
    val board = plan.board
    val ringing = scene.phase == TimerPhase.RINGING
    val paused = scene.phase == TimerPhase.PAUSED
    val split = view == TimerView.SPLIT
    val horizontal = if (split) Alignment.Start else Alignment.CenterHorizontally
    val textAlign = if (split) TextAlign.Start else TextAlign.Center
    val enter = remember(scene.lead.id, ringing) { Animatable(if (ringing && animate) 0f else 1f) }
    LaunchedEffect(enter) { enter.animateTo(1f, tween(ENTER_MS, easing = EnterEasing)) }
    val steady = remember { mutableFloatStateOf(1f) }
    val pulse = if (ringing && animate) alertPulse() else steady

    val kind = timerKind(scene.lead.kind, de)
    val captionText = (if (paused) (if (de) "Pausiert" else "Paused") else kind).uppercase(if (de) Locale.GERMAN else Locale.ENGLISH)
    val captionSize = (if (paused) scale.label else scale.caption) * textScale
    val name = when {
        ringing && scene.lead.kind == "reminder" -> SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(scene.lead.fireAt))
        else -> scene.lead.label.ifBlank { kind }
    }
    val label = name + if (!ringing && plan.rows == 0 && plan.hidden > 0) " · +${plan.hidden}" else ""
    val fraction = if (scene.lead.durationMs > 0) (scene.leftMs.toFloat() / scene.lead.durationMs).coerceIn(0f, 1f) else 0f
    val fill = if (paused) palette.muted else palette.progress
    val heroColor = when { ringing -> palette.alert; paused -> palette.muted; else -> palette.ink }
    val measure = min(board.w, scale.measure * (if (split) m.ledger else 1f))
    val spoken = when {
        ringing -> TimerText.ring(scene.lead, de)
        paused -> "$kind $name, " + (if (de) "pausiert, noch " else "paused, ") + TimerText.dur(scene.leftMs, de) + (if (de) "" else " left")
        else -> "$kind $name, " + (if (de) "noch " else "") + TimerText.dur(scene.leftMs, de) + (if (de) "" else " left")
    }

    val lead: @Composable ColumnScope.(Boolean) -> Unit = { inDial ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (paused) PauseMark(captionSize, palette.ink)
            BoardText(captionText, captionSize, if (paused) palette.ink else palette.muted, FontWeight.SemiBold, tracking = TRACK_CAPTION)
        }
        BoardText(
            scene.text, plan.valueSize, heroColor, if (ringing) FontWeight.Bold else FontWeight.SemiBold,
            lineHeight = if (ringing) m.lineAlert else 1f, maxLines = plan.lines, align = textAlign,
        )
        if (!ringing && !inDial) {
            Box(Modifier.padding(vertical = m.gap.dp).width(measure.dp).height(scale.progress.dp).clip(CircleShape).background(palette.line)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(fill))
            }
        }
        BoardText(
            label, scale.label * textScale, palette.ink, FontWeight.Medium,
            if (inDial) Modifier.widthIn(max = (plan.dial!!.w * m.dialLabel).dp) else Modifier, align = textAlign,
        )
    }

    Box(
        Modifier.absoluteOffset(board.x.dp, board.y.dp).size(board.w.dp, board.h.dp).graphicsLayer { alpha = enter.value }
            .clearAndSetSemantics { contentDescription = spoken; if (ringing) liveRegion = LiveRegionMode.Polite },
    ) {
        val stopInside = if (plan.stop != null && view != TimerView.POSTER) m.group + scale.stopHeight else 0f
        val fromTop = view == TimerView.ORBIT && (ringing || board.h > board.w)
        Column(
            Modifier.fillMaxSize().padding(bottom = stopInside.dp),
            verticalArrangement = Arrangement.spacedBy(m.gap.dp, if (fromTop) Alignment.Top else Alignment.CenterVertically),
            horizontalAlignment = horizontal,
        ) {
            val dial = plan.dial
            if (dial != null) {
                Box(Modifier.size(dial.w.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = scale.stroke.dp.toPx()
                        val topLeft = Offset(stroke / 2f, stroke / 2f)
                        val arc = Size(size.width - stroke, size.height - stroke)
                        if (ringing) {
                            drawArc(palette.alert, 0f, 360f, false, topLeft, arc, alpha = pulse.value, style = Stroke(stroke))
                        } else {
                            drawArc(palette.line, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
                            drawArc(fill, -90f, 360f * fraction, false, topLeft, arc, style = Stroke(stroke))
                        }
                    }
                    Column(
                        Modifier.width((dial.w * m.dialChord).dp), verticalArrangement = Arrangement.spacedBy(m.gap.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { lead(true) }
                }
            } else {
                lead(false)
            }
            QueueRows(scene.rest, plan.rows, measure, scale, palette, now, de, textScale, pausedLeft)
            val count = if (ringing) scene.rest.size else if (plan.rows > 0) plan.hidden else 0
            if (count > 0) BoardText(moreText(count, de), scale.meta * textScale, palette.muted, FontWeight.Normal)
        }
    }

    plan.stop?.let { s ->
        val stopLabel = if (de) "Stopp" else "Stop"
        if (view != TimerView.ORBIT) {
            // The alert outline: the only thing that pulses. Text and the Stop fill keep full contrast.
            Box(
                Modifier.absoluteOffset((s.x - m.haloOffset).dp, (s.y - m.haloOffset).dp)
                    .size((s.w + 2 * m.haloOffset).dp, (s.h + 2 * m.haloOffset).dp).graphicsLayer { alpha = enter.value * pulse.value }
                    .border(m.haloWidth.dp, palette.alert, RoundedCornerShape((RADIUS_STOP + m.haloOffset).dp)),
            )
        }
        // A press that began on the previous alert must not complete on its successor.
        androidx.compose.runtime.key(scene.lead.id) {
            Box(
                Modifier.absoluteOffset(s.x.dp, s.y.dp).size(s.w.dp, s.h.dp).graphicsLayer { alpha = enter.value }.clip(RoundedCornerShape(RADIUS_STOP.dp))
                    .background(palette.alert).clickable(onClickLabel = stopLabel, role = Role.Button, onClick = onStop),
                contentAlignment = Alignment.Center,
            ) { BoardText(stopLabel, scale.button * textScale, palette.onAlert, FontWeight.Bold) }
        }
    }

    if (clock != null) {
        // Clock standby: the clock takes the place of the eyes and gives way to the countdown.
        val face = plan.face
        Column(
            Modifier.absoluteOffset(face.x.dp, face.y.dp).size(face.w.dp, face.h.dp),
            verticalArrangement = Arrangement.spacedBy(m.group.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoardText(clock, scale.clock.toFloat(), palette.muted, FontWeight.Normal, lineHeight = 1f)
            QueueRows(scene.rest, plan.clockRows, min(face.w - 2 * scale.inset, scale.measure.toFloat()), scale, palette, now, de, textScale, pausedLeft)
        }
    }
}
