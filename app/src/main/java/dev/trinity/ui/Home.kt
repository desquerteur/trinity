package dev.trinity.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trinity.TrinityApp
import dev.trinity.models.ModelCatalog
import dev.trinity.voice.EyeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Holding a finger still on the face this long opens the menu (the normal long press there is "curious"). */
private const val MENU_HOLD_MS = 1600L

/** Taps closer together than this belong to one series (double tap, repeated pokes). */
private const val TAP_SERIES_MS = 350L

/**
 * The main face. Standby after inactivity: dimmed eyes, black screen or a clock, as configured per
 * device.
 *
 * Touch (one hand-written gesture loop, because the face needs the raw finger position and timing):
 *  - Tap anywhere except on an eye: talk (push-to-talk), or stop Trinity while it speaks / thinks.
 *    This fires at once, without waiting for a possible double tap.
 *  - Tap on an eye: a poke. He blinks, the eye stays shut for a moment, and pokes in a row make him
 *    annoyed and finally sulky. A poke never starts listening; it still stops him while he speaks
 *    or thinks, because "tap = be quiet" must work everywhere.
 *  - A second tap right after a tap (not on an eye) startles him, further taps count as pokes; none
 *    of them triggers push-to-talk again.
 *  - Drag: the eyes follow the finger. Slow strokes above the eyes, below them or on the cheeks pet
 *    him, quick rubbing makes him dizzy. A drag never talks and never opens the menu.
 *  - Long press outside the face (the free area around it and the outer screen margin): menu, as
 *    before.
 *  - Long press on the face: a curious look at the finger; keep holding ([MENU_HOLD_MS]) and the
 *    menu opens there as well, so the menu stays reachable from anywhere on the screen.
 *  - While the face sleeps (standby) there are no touch reactions: any touch wakes it, a tap talks
 *    and a long press opens the menu, exactly as before.
 * Touch reactions are always on; they only move the eyes (plus a short haptic tick).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Home(onNavigate: (String) -> Unit) {
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    // The face reads the live audio levels itself, once per frame. Home sees the status without the
    // microphone level, otherwise the whole screen would recompose for every audio frame.
    val voiceFlow = remember { rt.voice.status.map { it.copy(micLevel = 0f) }.distinctUntilChanged() }
    val voice by voiceFlow.collectAsState(rt.voice.status.value.copy(micLevel = 0f))
    val view by rt.cluster.view.collectAsState()
    val downloads by rt.downloader.states.collectAsState()
    val roles by rt.roles.collectAsState()
    val portable by rt.portableEvent.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    val face = remember { FaceController() }
    val layout = remember { FaceLayout() }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(face) { rt.voice.status.collect { face.micLevel = it.micLevel } }
    LaunchedEffect(face) { rt.tts.level.collect { face.ttsLevel = it } }
    val timers by rt.timers.items.collectAsState()
    val ringing by rt.timers.ringing.collectAsState()
    // Where the eyes are drawn, in pixels. A timer view can move them into a part of the screen;
    // the gesture loop below reads the same frame, so touch and drawing always agree.
    val eyeFrame = remember { mutableStateOf(Rect.Zero) }
    val context = LocalContext.current
    val still = remember { reducedMotion(context) }
    // a timer starts ringing: he jumps (startle), then keeps the wide-awake alert face
    LaunchedEffect(voice.state) { if (voice.state == EyeState.ALERT) face.startle() }
    // a ringing timer always wins over the menu, so its board and Stop button are never hidden
    LaunchedEffect(ringing?.id) { if (ringing != null) menu = false }

    val active = voice.state !in setOf(EyeState.IDLE, EyeState.SLEEPING, EyeState.MUTED, EyeState.DISCONNECTED)
    val idleFor = now - maxOf(rt.voice.lastInteraction, lastTouch) // touching the face keeps it awake
    val standby = !active && !menu && idleFor > cfg.system.standbyAfterSeconds * 1000L
    val hour = SimpleDateFormat("H", Locale.US).format(Date(now)).toInt()
    val night = cfg.system.nightMode && (hour >= 22 || hour < 7)
    val shownState = when {
        voice.state == EyeState.IDLE && view.paired && !view.connected && cfg.knownMembers.any { it.deviceId != cfg.deviceId } -> EyeState.DISCONNECTED
        standby && voice.state == EyeState.IDLE -> EyeState.SLEEPING
        else -> voice.state
    }
    val showEyes = !(standby && (cfg.system.standby == "black" || cfg.system.standby.startsWith("clock")))
    val faceLive by rememberUpdatedState(showEyes && !standby)
    val eyeShape by rememberUpdatedState(cfg.system.eyeShape)
    val talkOrStop = remember {
        {
            when (rt.voice.status.value.state) {
                EyeState.SPEAKING, EyeState.THINKING, EyeState.ALERT -> rt.voice.interrupt()
                else -> rt.voice.triggerPushToTalk()
            }
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .semantics {
                onClick(label = "Talk or stop") { talkOrStop(); true }
                onLongClick(label = "Menu") { menu = true; true }
            }
            .pointerInput(Unit) {
                val longPressMs = viewConfiguration.longPressTimeoutMillis
                val slop = viewConfiguration.touchSlop
                var lastTapUp = 0L
                var tapSeries = 0
                awaitEachGesture {
                    val down = awaitFirstDown()
                    lastTouch = System.currentTimeMillis()
                    val live = faceLive
                    val frame = eyeFrame.value.takeIf { !it.isEmpty } ?: Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
                    layout.set(frame.width, frame.height, eyeShape)
                    val downZone = if (live) layout.zoneAt(down.position.x - frame.left, down.position.y - frame.top) else FaceZone.REST
                    if (live) face.touchDown(layout.faceX(down.position.x - frame.left), layout.faceY(down.position.y - frame.top), downZone, down.uptimeMillis)
                    var last = down.uptimeMillis
                    var moved = false
                    var held = 0 // 0 = not yet, 1 = long press shown as curiosity, 2 = menu opened
                    var lifted = false
                    while (true) {
                        val deadline = when {
                            moved || held == 2 -> -1L
                            held == 0 -> down.uptimeMillis + longPressMs
                            else -> down.uptimeMillis + MENU_HOLD_MS
                        }
                        val event = if (deadline < 0L) awaitPointerEvent()
                        else withTimeoutOrNull((deadline - last).coerceAtLeast(1L)) { awaitPointerEvent() }
                        if (event == null) { // the finger rested until the deadline
                            last = deadline
                            if (held == 0 && downZone.onFace) {
                                held = 1
                                face.longPress()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else {
                                held = 2
                                menu = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            continue
                        }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        last = change.uptimeMillis
                        if (change.changedToUpIgnoreConsumed()) { lifted = true; break }
                        if (!moved && (change.position - down.position).getDistance() > slop) moved = true
                        if (live) {
                            val p = change.position
                            val x = p.x - frame.left
                            val y = p.y - frame.top
                            face.touchMove(layout.faceX(x), layout.faceY(y), layout.zoneAt(x, y), change.uptimeMillis, moved)
                        }
                        if (moved) change.consume()
                    }
                    if (live) face.touchUp()
                    lastTouch = System.currentTimeMillis()
                    if (lifted && !moved && held == 0) {
                        tapSeries = if (down.uptimeMillis - lastTapUp < TAP_SERIES_MS) tapSeries + 1 else 1
                        lastTapUp = last
                        when {
                            live && downZone.isEye -> {
                                face.poke(if (downZone == FaceZone.LEFT_EYE) -1 else 1, hard = tapSeries >= 2)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val st = rt.voice.status.value.state
                                if (st == EyeState.SPEAKING || st == EyeState.THINKING || st == EyeState.ALERT) rt.voice.interrupt()
                            }
                            !live || tapSeries == 1 -> talkOrStop()
                            tapSeries == 2 -> face.startle()
                            else -> {
                                face.poke(0)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                }
            }
    ) {
        // Timer views (style.md, "Timer views"): a countdown or an alert borrows space from the face.
        // Clock standby uses Orbit, landscape Split, portrait Poster; black standby shows nothing.
        val de = cfg.system.language != "en"
        val clockStandby = standby && cfg.system.standby.startsWith("clock")
        // a ringing timer is never hidden, even in black standby
        val blackStandby = standby && ringing == null && cfg.system.standby == "black"
        val timerView = when { clockStandby -> TimerView.ORBIT; maxWidth > maxHeight -> TimerView.SPLIT; else -> TimerView.POSTER }
        val timerScale = if (minOf(maxWidth, maxHeight) >= 600.dp) TabletScale else PhoneScale
        val timerPalette = if (night) TimerDim else TimerNormal
        val density = LocalDensity.current
        val textScale = density.fontScale.coerceIn(1f, TimerMetrics.fontScaleMax)
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val scene = if (blackStandby) null else timerScene(timers, ringing, now, de)
        val plan = scene?.let {
            timerPlan(
                timerView, timerScale, maxWidth.value, maxHeight.value, it, clockStandby, eyeRatio(cfg.system.eyeShape),
                floatArrayOf(
                    safe.calculateLeftPadding(direction).value, safe.calculateTopPadding().value,
                    safe.calculateRightPadding(direction).value, safe.calculateBottomPadding().value,
                ),
                // a spoken caption needs the bottom of the screen; the queue gives way first
                if (active && voice.caption.isNotBlank() && ringing == null) TimerMetrics.captionReserve else TimerMetrics.reserve,
                textScale,
            )
        }
        // The eyes move into their frame on the expression spring (stiffness 200, damping 0.62).
        val frameSpec: AnimationSpec<Float> = if (still) snap() else spring(dampingRatio = 0.62f, stiffness = 200f)
        val frameX by animateFloatAsState(plan?.face?.x ?: 0f, frameSpec, label = "eyeFrameX")
        val frameY by animateFloatAsState(plan?.face?.y ?: 0f, frameSpec, label = "eyeFrameY")
        val frameW by animateFloatAsState(plan?.face?.w ?: maxWidth.value, frameSpec, label = "eyeFrameW")
        val frameH by animateFloatAsState(plan?.face?.h ?: maxHeight.value, frameSpec, label = "eyeFrameH")
        SideEffect {
            eyeFrame.value = with(density) { Rect(frameX.dp.toPx(), frameY.dp.toPx(), (frameX + frameW).dp.toPx(), (frameY + frameH).dp.toPx()) }
        }

        if (showEyes) {
            Eyes(
                face, shownState, Color(cfg.system.eyeColor), Modifier.absoluteOffset(frameX.dp, frameY.dp).size(frameW.dp, frameH.dp),
                brightness = cfg.brightness * (if (night) 0.5f else 1f), speed = cfg.system.animationSpeed, shape = cfg.system.eyeShape,
                dim = standby && cfg.system.standby == "eyes_dim",
            )
        }
        if (clockStandby && plan == null) {
            // OLED burn-in protection: the clock drifts slowly across the screen
            val shift = ((now / 60000) % 7).toInt() - 3
            Column(Modifier.align(Alignment.Center).padding(start = (shift * 6).coerceAtLeast(0).dp, top = (shift * -5).coerceAtLeast(0).dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)), color = Color(cfg.system.eyeColor).copy(alpha = if (night) 0.35f else 0.8f), fontSize = 88.sp)
                if (cfg.system.standby == "clock_date") Text(SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()).format(Date(now)), color = TextDim, fontSize = 18.sp)
                // only alarms and reminders are set: one quiet line under the clock
                if (timers.isNotEmpty()) Text(timerQuietLine(timers, now, de), color = timerPalette.muted, fontSize = timerScale.label.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (plan != null && scene != null && !menu) {
            // A countdown or an alert: the timer board. In standby it drifts a little once a minute against burn-in.
            val drift = if (standby) ((now / 60000) % 7).toInt() - 3 else 0
            Box(Modifier.fillMaxSize().absoluteOffset((drift * TimerMetrics.driftX / 3f).dp, (drift * -TimerMetrics.driftY / 3f).dp)) {
                TimerBoard(
                    timerView, plan, scene, timerScale, timerPalette, now, de, textScale, animate = !still && !night,
                    clock = if (clockStandby) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)) else null,
                    // Stop ends the alert and nothing else; the button consumes its tap, so it never talks or pokes.
                    onStop = { if (!rt.timers.stopRinging()) rt.voice.interrupt() },
                )
            }
        } else if (timers.isNotEmpty() && !menu && !blackStandby && !clockStandby) {
            // Only alarms and reminders are set: the face stays the face, with one quiet line at the top.
            Text(
                timerQuietLine(timers, now, de),
                Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = timerScale.inset.dp, start = timerScale.inset.dp, end = timerScale.inset.dp),
                color = timerPalette.muted, fontSize = timerScale.label.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        // microphone indicator (always visible): cyan = listening for wake word, white = recording, grey = muted
        val micColor = when {
            !voice.micActive -> Color(0xFF55606A)
            voice.state == EyeState.LISTENING -> Color.White
            else -> Color(cfg.system.eyeColor).copy(alpha = 0.6f)
        }
        Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 14.dp).size(8.dp).background(micColor, CircleShape))

        // captions and status (faint, only when relevant)
        Column(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 32.dp, start = 24.dp, end = 24.dp).widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // while something rings the timer board owns the text, so the spoken caption stays hidden
            if (active && voice.caption.isNotBlank() && ringing == null) Text(voice.caption, color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, textAlign = TextAlign.Center, maxLines = 3)
            // while something rings, download status gives way so it cannot cover or steal the Stop button
            val pending = if (ringing != null) emptyList() else downloads.values.filter { it.phase != "done" }
            pending.forEach { d ->
                val title = ModelCatalog.byId(d.id)?.title ?: d.id
                if (d.phase == "error" || d.phase == "waiting") {
                    Text((if (d.phase == "error") "Download failed: " else "Download waiting: ") + "$title – ${d.error}", color = if (d.phase == "error") Color(0xFFFF6B6B) else Color(0xFFFFC857), fontSize = 12.sp, textAlign = TextAlign.Center)
                    TextButton({ rt.net.refresh(); rt.downloader.retryAll() }) { Text("Retry now", color = Accent, fontSize = 12.sp) }
                } else {
                    Text("${d.phase.replaceFirstChar { it.uppercase() }} $title  ${(d.fraction * 100).toInt()} %", color = TextDim, fontSize = 12.sp)
                    LinearProgressIndicator(progress = { d.fraction }, modifier = Modifier.widthIn(max = 320.dp))
                }
            }
            if (!active && !standby) UpdateBanner()
            if (!active && !standby && portable.isNotBlank()) Text(portable, color = TextDim, fontSize = 12.sp, textAlign = TextAlign.Center)
            if (!active && !standby && voice.state == EyeState.ERROR) Text(voice.caption, color = Color(0xFFFF6B6B), fontSize = 12.sp)
        }

        if (menu) Menu(onClose = { menu = false }, onNavigate = { menu = false; onNavigate(it) })
    }
}

@Composable
private fun Menu(onClose: () -> Unit, onNavigate: (String) -> Unit) {
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    val view by rt.cluster.view.collectAsState()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f)).combinedClickableNoRipple(onClose).safeDrawingPadding().padding(12.dp)) {
        // Scrolls when the screen is short (phones in landscape) so the lower rows stay reachable.
        Column(
            Modifier.align(Alignment.Center).background(Surface1, RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(20.dp).widthIn(min = 260.dp, max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(cfg.system.assistantName, color = Color.White, fontSize = 22.sp)
            Text("${cfg.deviceName} · ${cfg.room.ifBlank { "no room" }} · ${view.systemName}", color = TextDim, fontSize = 13.sp)
            Text(
                (if (view.isCoordinator) "Coordinator" else if (view.connected) "Connected" else "Not connected") +
                    " · ${view.members.count { it.online }} device(s) online · ${rt.roles.value.joinToString { it.name.lowercase().replace('_', ' ') }}",
                color = TextDim, fontSize = 12.sp,
            )
            Row { }
            TextButton({ rt.store.updateAsync { it.copy(muted = !it.muted) } }) { Text(if (cfg.muted) "Unmute microphone" else "Mute microphone", color = Accent) }
            TextButton({ onNavigate("cluster") }) { Text("Devices & cluster", color = Accent) }
            TextButton({ onNavigate("add") }) { Text("Add device", color = Accent) }
            Text("Web: ${rt.web.urls().first}", color = TextDim, fontSize = 12.sp)
            val upd by rt.updates.state.collectAsState()
            TextButton({ onNavigate("settings") }) { Text(if (upd.offer != null) "Settings · update available" else "Settings", color = Accent) }
            TextButton({ onNavigate("log") }) { Text("Diagnostics", color = Accent) }
            TextButton(onClose) { Text("Close", color = TextDim) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableNoRipple(onClick: () -> Unit) = this.then(
    Modifier.combinedClickable(interactionSource = null, indication = null, onClick = onClick)
)

@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val lines by dev.trinity.core.TLog.lines.collectAsState()
    Page("Diagnostics", onBack = onBack) {
        Hint("Technical log of this device (no audio, no conversation content).")
        lines.takeLast(200).reversed().forEach { Text(it, color = Color(0xFFB8C4CC), fontSize = 11.sp) }
        Row(Modifier.alpha(0f)) {}
    }
}
