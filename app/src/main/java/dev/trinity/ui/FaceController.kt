package dev.trinity.ui

import dev.trinity.voice.EyeState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Trinity's temper. Driven by touch only; it never changes what the assistant does. */
enum class Mood { CALM, HAPPY, ANNOYED, SULKING }

/** Where a finger is, relative to the face. */
enum class FaceZone {
    LEFT_EYE, RIGHT_EYE, HEAD, CHIN, LEFT_SIDE, RIGHT_SIDE, REST;

    val isEye: Boolean get() = this == LEFT_EYE || this == RIGHT_EYE
    val pettable: Boolean get() = this == HEAD || this == CHIN || this == LEFT_SIDE || this == RIGHT_SIDE
    /** Part of the face itself (everything except the free area around it). */
    val onFace: Boolean get() = this != REST
}

/**
 * The mood state machine: pokes raise [irritation], petting lowers it and (once he has calmed
 * down) raises [affection]; both decay over time, so every mood drifts back to CALM on its own.
 * Thresholds have hysteresis so the mood does not flicker at a boundary.
 *
 * Pokes in a row escalate calm -> annoyed (irritated, then [grumpiness] rises) -> sulking.
 */
class MoodMachine {
    var irritation = 0f; private set
    var affection = 0f; private set
    var mood = Mood.CALM; private set

    /** 0 = merely irritated .. 1 = grumpy, about to sulk. */
    val grumpiness: Float get() = ((irritation - GRUMPY_FROM) / (SULK_ENTER - GRUMPY_FROM)).coerceIn(0f, 1f)

    fun poke(strength: Float = 1f) {
        irritation = min(1f, irritation + POKE * strength)
        affection = max(0f, affection - 0.3f)
        resolve()
    }

    /** [seconds] of stroking. Petting calms first and only then makes him happy. */
    fun pet(seconds: Float) {
        irritation = max(0f, irritation - PET_CALMS * seconds)
        if (irritation < ANNOY_ENTER) affection = min(1f, affection + PET_PLEASES * seconds)
        resolve()
    }

    fun update(seconds: Float) {
        irritation = max(0f, irritation - (if (mood == Mood.SULKING) 0.03f else 0.04f) * seconds)
        affection = max(0f, affection - 0.07f * seconds)
        resolve()
    }

    private fun resolve() {
        mood = when {
            irritation >= SULK_ENTER -> Mood.SULKING
            mood == Mood.SULKING && irritation >= SULK_EXIT -> Mood.SULKING
            irritation >= ANNOY_ENTER -> Mood.ANNOYED
            (mood == Mood.ANNOYED || mood == Mood.SULKING) && irritation >= ANNOY_EXIT -> Mood.ANNOYED
            affection >= HAPPY_ENTER -> Mood.HAPPY
            mood == Mood.HAPPY && affection >= HAPPY_EXIT -> Mood.HAPPY
            else -> Mood.CALM
        }
    }

    companion object {
        const val POKE = 0.2f
        const val ANNOY_ENTER = 0.3f
        const val ANNOY_EXIT = 0.12f
        const val GRUMPY_FROM = 0.5f
        const val SULK_ENTER = 0.75f
        const val SULK_EXIT = 0.45f
        const val HAPPY_ENTER = 0.35f
        const val HAPPY_EXIT = 0.12f
        const val PET_CALMS = 0.3f
        const val PET_PLEASES = 0.4f
    }
}

/**
 * Static geometry of the face for a canvas size: where the eyes sit and which zone a point is in.
 * Shared by the renderer and the touch handling so both agree. Allocation-free.
 */
class FaceLayout {
    var width = 0f; private set
    var height = 0f; private set
    var cx = 0f; private set
    var cy = 0f; private set
    /** Nominal eye width in pixels; the unit of all [FaceController] coordinates. */
    var baseW = 1f; private set
    /** Eye height / width for the configured shape. */
    var ratio = 1.28f; private set
    var gap = 0f; private set
    var narrow = false; private set
    private var shapeName: String? = null

    fun set(w: Float, h: Float, shape: String) {
        if (w == width && h == height && shape == shapeName) return
        width = w; height = h; shapeName = shape
        val landscape = w > h
        baseW = max(1f, if (landscape) min(w * 0.22f, h * 0.42f) else min(w * 0.3f, h * 0.2f))
        ratio = when (shape) { "round" -> 1.0f; "narrow" -> 0.62f; else -> 1.28f }
        narrow = shape == "narrow"
        gap = baseW * (if (landscape) 0.62f else 0.48f)
        cx = w / 2f
        cy = h / 2f
    }

    /** Pixel -> face coordinates (origin at the face centre, unit = one eye width). */
    fun faceX(x: Float) = (x - cx) / baseW
    fun faceY(y: Float) = (y - cy) / baseW

    fun zoneAt(x: Float, y: Float): FaceZone {
        // The outer screen margin always belongs to nobody, so the menu long-press is always in reach.
        if (x < width * 0.06f || x > width * 0.94f || y < height * 0.05f || y > height * 0.95f) return FaceZone.REST
        val eyeH = baseW * ratio
        val dx = abs(x - cx)
        val dy = y - cy
        val eyeCx = gap / 2f + baseW / 2f
        if (abs(dx - eyeCx) <= baseW * 0.56f && abs(dy) <= eyeH * 0.56f) return if (x < cx) FaceZone.LEFT_EYE else FaceZone.RIGHT_EYE
        val faceHalf = gap / 2f + baseW * 1.2f
        val top = -eyeH / 2f
        val bottom = eyeH / 2f
        if (dx <= faceHalf) {
            if (dy < -baseW * 1.1f + top || dy > bottom + baseW * 1.1f) return FaceZone.REST
            // between the eyes: upper half counts as forehead, lower half as chin
            return if (dy < 0f) FaceZone.HEAD else FaceZone.CHIN
        }
        if (dx <= faceHalf + baseW * 0.7f && dy >= top - baseW * 0.3f && dy <= bottom + baseW * 0.3f) {
            return if (x < cx) FaceZone.LEFT_SIDE else FaceZone.RIGHT_SIDE
        }
        return FaceZone.REST
    }
}

/** Target expression for a system state. Values are approached with springs, never set. */
internal class Expr(
    val open: Float,      // 0 closed .. 1 open
    val scale: Float,     // overall size
    val squash: Float,    // <1 wider/flatter, >1 taller
    val tilt: Float,      // degrees, mirrored on the right eye (negative = stern, positive = worried)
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
    // a timer rings: wide awake, bright, looking up a little
    EyeState.ALERT -> Expr(1f, 1.2f, 1.1f, 3f, 0f, 0f, 1.3f, -0.2f)
}

/** A damped spring integrated with semi-implicit Euler; stable for the 8 ms sub-steps used here. */
internal class Spring(var x: Float, private var k: Float, zeta: Float) {
    var v = 0f
    private var c = 2f * zeta * sqrt(k)
    fun tune(k: Float, zeta: Float) { this.k = k; c = 2f * zeta * sqrt(k) }
    fun step(target: Float, dt: Float) { v += ((target - x) * k - v * c) * dt; x += v * dt }
    fun snap(value: Float) { x = value; v = 0f }
}

/**
 * The brain behind Trinity's face. Pure Kotlin, no Android or Compose types, so it is unit-testable.
 *
 * Every frame [update] blends three layers into per-eye draw values:
 *  1. the system [state] (what the voice pipeline is really doing) - always the base,
 *  2. voice loudness while listening (flinch when shouted at, lean in for whispers) and the level
 *     pulse while listening / speaking,
 *  3. touch reactions and the [mood] they build up.
 * All values move through springs or eased timelines, so nothing ever jumps. While the system is
 * busy (listening, understanding, thinking, speaking, error) the touch layer is attenuated and
 * shortened so the real state stays readable.
 *
 * Coordinates are in "face units": origin at the face centre, x right, y down, 1 = one eye width.
 * Main-thread only. [update] does not allocate.
 */
class FaceController(private val rng: Random = Random.Default) {
    val mood = MoodMachine()

    // ---- inputs (set by the UI) ------------------------------------------------------------
    var state: EyeState = EyeState.IDLE
    /** Live microphone level 0..1, used while LISTENING. */
    var micLevel = 0f
    /** Live speech output level 0..1, used while SPEAKING. */
    var ttsLevel = 0f
    /** Animation speed from the device settings; scales all clocks. */
    var speed = 1f
    /** Standby "dimmed eyes". */
    var dim = false

    // ---- outputs (read by the renderer after update) ---------------------------------------
    /** Per eye (0 = left, 1 = right): centre offset in face units. */
    val eyeX = FloatArray(2)
    val eyeY = FloatArray(2)
    /** Per eye: size relative to the nominal eye width / height. */
    val eyeW = FloatArray(2) { 1f }
    val eyeH = FloatArray(2) { 1f }
    /** Per eye: 0.03 closed .. 1 open. */
    val eyeOpen = FloatArray(2) { 1f }
    /** Per eye: rotation in degrees. */
    val eyeTilt = FloatArray(2)
    /** Per eye: how much of the eye the upper lid covers (0..0.8) and the lid's slant in degrees. */
    val eyeLid = FloatArray(2)
    val eyeSlant = FloatArray(2)
    var smile = 0f; private set
    /** Rotation of the whole face in degrees (wiggle, head tilt). */
    var faceRot = 0f; private set
    var glow = 0.85f; private set
    /** 0..1 blend towards the error tint / the grey "offline" tint. */
    var errorMix = 0f; private set
    var greyMix = 0f; private set

    // ---- read-only insight (tests, diagnostics) --------------------------------------------
    val flinchAmount: Float get() = flinchS.x
    val leanInAmount: Float get() = leanS.x
    val dizzyAmount: Float get() = dizzyS.x
    val gazeX: Float get() = gazeXS.x
    val gazeY: Float get() = gazeYS.x

    // ---- springs: expression ---------------------------------------------------------------
    private val openS = Spring(1f, 200f, 0.62f)
    private val scaleS = Spring(1f, 200f, 0.62f)
    private val squashS = Spring(1f, 200f, 0.62f)
    private val tiltS = Spring(0f, 200f, 0.62f)
    private val smileS = Spring(0f, 200f, 0.7f)
    private val asymS = Spring(0f, 200f, 0.7f)
    private val lidS = Spring(0f, 200f, 0.85f)
    private val slantS = Spring(0f, 200f, 0.85f)
    private val glowS = Spring(0.85f, 40f, 1f)
    private val offXS = Spring(0f, 200f, 0.6f)
    private val offYS = Spring(0f, 200f, 0.6f)
    private val rotS = Spring(0f, 160f, 0.7f)
    private val gazeXS = Spring(0f, 80f, 0.85f)
    private val gazeYS = Spring(0f, 80f, 0.85f)
    private val errS = Spring(0f, 50f, 1f)
    private val greyS = Spring(0f, 50f, 1f)

    // ---- springs: layer weights (critically damped, 0..1) ----------------------------------
    private val annoyS = Spring(0f, 30f, 1f)
    private val sulkS = Spring(0f, 30f, 1f)
    private val happyS = Spring(0f, 30f, 1f)
    private val petS = Spring(0f, 90f, 1f)
    private val chinS = Spring(0f, 90f, 1f)
    private val sideS = Spring(0f, 90f, 1f)
    private val curiousS = Spring(0f, 120f, 1f)
    private val dizzyS = Spring(0f, 60f, 1f)
    private val hurtS = Spring(0f, 250f, 1f)
    private val followS = Spring(0f, 120f, 1f)
    private val scanS = Spring(0f, 40f, 1f)
    private val flinchS = Spring(0f, 700f, 0.75f)
    private val leanS = Spring(0f, 25f, 0.9f)
    private val startleS = Spring(0f, 300f, 0.8f)
    private val liveGainS = Spring(0f, 80f, 1f)
    private val breathAmpS = Spring(0.015f, 20f, 1f)
    private val coverLS = Spring(0f, 200f, 1f)
    private val coverRS = Spring(0f, 200f, 1f)

    // ---- targets for the current frame (fields, so the sub-step loop needs no allocation) ---
    private var tOpen = 1f; private var tScale = 1f; private var tSquash = 1f; private var tTilt = 0f
    private var tSmile = 0f; private var tAsym = 0f; private var tLid = 0f; private var tSlant = 0f
    private var tGlow = 0.85f; private var tOffX = 0f; private var tOffY = 0f; private var tRot = 0f
    private var tGazeX = 0f; private var tGazeY = 0f; private var tErr = 0f; private var tGrey = 0f
    private var tAnnoy = 0f; private var tSulk = 0f; private var tHappy = 0f; private var tPet = 0f
    private var tChin = 0f; private var tSide = 0f; private var tCurious = 0f; private var tDizzy = 0f
    private var tHurt = 0f; private var tFollow = 0f; private var tScan = 0f; private var tFlinch = 0f
    private var tLean = 0f; private var tStartle = 0f; private var tLiveGain = 0f; private var tBreathAmp = 0f
    private var tCoverL = 0f; private var tCoverR = 0f

    // ---- clocks ----------------------------------------------------------------------------
    private var breathPhase = 0f
    private var wigglePhase = 0f
    private var bobPhase = 0f
    private var scanPhase = 0f
    private var dizzyPhase = 0f
    private var frame = 0
    private var first = true
    private var lastState = EyeState.IDLE
    private var fullRateFor = 0f
    private var busy = false

    // ---- blink -----------------------------------------------------------------------------
    private var blinkPhase = -1f
    private var blinkClose = 0.065f
    private var blinkHold = 0.025f
    private var blinkOpen = 0.11f
    private var nextBlink = 2.5f
    private var doubleQueued = false   // a second blink follows the running one
    private var blinkSecond = false    // the next blink is that second one
    private var forceDouble = false    // the next blink is a double blink for sure

    // ---- gaze ------------------------------------------------------------------------------
    private var wanderX = 0f
    private var wanderY = 0f
    private var wanderT = 0.8f
    private var microX = 0f
    private var microY = 0f
    private var saccadeT = 1f
    private var sulkDir = 1f

    // ---- voice -----------------------------------------------------------------------------
    private var lvl = 0f
    private var speechAvg = 0.5f
    private var loudT = 0f
    private var quietT = 0f
    private var flinchHold = 0f

    // ---- touch -----------------------------------------------------------------------------
    private var touching = false
    private var dragging = false
    private var curious = false
    private var fingerX = 0f
    private var fingerY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var strokeZone = FaceZone.REST
    private var overEye = 0
    private var segX = 0f
    private var segY = 0f
    private var segStartMs = 0L
    private var dirX = 0f
    private var dirY = 0f
    private var lastReversalMs = 0L
    private var rubEnergy = 0f
    private var petHold = 0f
    private var busyTouch = 0f
    private var startleT = 0f
    private var wasDizzy = false
    private val pokeT = floatArrayOf(-1f, -1f)
    private val pokeHold = floatArrayOf(0.55f, 0.55f)
    private val pokeFrom = floatArrayOf(1f, 1f)
    private val pokeQuick = booleanArrayOf(false, false)

    // =========================================================================================
    // Touch input
    // =========================================================================================

    fun touchDown(x: Float, y: Float, zone: FaceZone, timeMs: Long) {
        touching = true; dragging = false; curious = false
        fingerX = x; fingerY = y; lastX = x; lastY = y
        strokeZone = if (zone.pettable) zone else FaceZone.REST
        overEye = 0
        segX = 0f; segY = 0f; segStartMs = timeMs
        dirX = 0f; dirY = 0f
        lastReversalMs = timeMs - 10_000L
        // a sulking Trinity turns away from the hand
        if (mood.mood == Mood.SULKING && abs(x) > 0.15f) sulkDir = if (x > 0f) -1f else 1f
    }

    /**
     * Finger moved. [drag] is true once the movement is a real drag (past the touch slop): from then
     * on the stroke is analysed - slow strokes pet, quick back-and-forth rubbing makes him dizzy.
     */
    fun touchMove(x: Float, y: Float, zone: FaceZone, timeMs: Long, drag: Boolean) {
        if (!touching) return
        val dx = x - lastX
        val dy = y - lastY
        lastX = x; lastY = y; fingerX = x; fingerY = y
        if (!drag) return
        if (!dragging) { dragging = true; curious = false; segX = 0f; segY = 0f; segStartMs = timeMs }
        if (strokeZone == FaceZone.REST && zone.pettable) strokeZone = zone
        overEye = when (zone) { FaceZone.LEFT_EYE -> -1; FaceZone.RIGHT_EYE -> 1; else -> 0 }
        segX += dx; segY += dy
        val seg = sqrt(segX * segX + segY * segY)
        if (seg < SEGMENT) return
        val secs = ((timeMs - segStartMs) / 1000f).coerceIn(0.004f, 0.12f)
        val ux = segX / seg
        val uy = segY / seg
        if (dirX == 0f && dirY == 0f) {
            dirX = ux; dirY = uy
        } else if (ux * dirX + uy * dirY < -0.35f) {
            // direction reversal: quick ones in a row are "rubbing"
            rubEnergy = min(RUB_MAX, rubEnergy + if (timeMs - lastReversalMs < 450L) 0.4f else 0.12f)
            lastReversalMs = timeMs
            dirX = ux; dirY = uy
        } else {
            val bx = dirX * 0.5f + ux * 0.5f
            val by = dirY * 0.5f + uy * 0.5f
            val bl = sqrt(bx * bx + by * by)
            if (bl > 1e-3f) { dirX = bx / bl; dirY = by / bl }
        }
        if (strokeZone.pettable) {
            petHold = 0.3f
            // rubbing is fun but not soothing
            mood.pet(if (rubEnergy < DIZZY_FROM) secs else secs * 0.3f)
        }
        segX = 0f; segY = 0f; segStartMs = timeMs
    }

    /** The finger has rested on the face long enough: curious look at it. */
    fun longPress() { if (touching && !dragging) curious = true }

    fun touchUp() {
        // the pleasure of being petted lingers a moment - unless he has work to do
        if (petHold > 0f && !busy) petHold = 0.8f
        touching = false; dragging = false; curious = false; overEye = 0
    }

    /**
     * A poke. [eye] -1 = left eye, 1 = right eye, 0 = a jab somewhere else on the face.
     * [hard] for a double tap. The poked eye slams shut, stays closed, then opens carefully.
     */
    fun poke(eye: Int, hard: Boolean = false) {
        mood.poke(if (hard) 1.5f else 1f)
        if (eye != 0) {
            val i = if (eye < 0) 0 else 1
            pokeFrom[i] = pokeLid(i)
            pokeT[i] = 0f
            pokeQuick[i] = busy
            pokeHold[i] = if (busy) 0.18f else if (hard) 0.95f else 0.55f
            offXS.v += -eye * 2.5f // recoil away from the finger
            sulkDir = -eye.toFloat()
        }
        scaleS.v -= 1.2f
        blinkNow()
    }

    /** Surprise (double tap next to the eyes): wide eyes, a little jump, then a double blink. */
    fun startle() {
        startleT = if (busy) 0.2f else 0.4f
        scaleS.v += 1.5f
        offYS.v -= 1.5f
        if (blinkPhase < 0f) { nextBlink = startleT + 0.05f; forceDouble = true; blinkSecond = false }
    }

    // =========================================================================================
    // Frame update
    // =========================================================================================

    /**
     * Advances the face by [dtSeconds] and refreshes the output values.
     * Returns whether the face should be redrawn this frame (a resting, sleeping face only asks
     * for every third frame to save power).
     */
    fun update(dtSeconds: Float): Boolean {
        val dtReal = if (dtSeconds > 0f && dtSeconds < 1e6f) min(dtSeconds, 0.05f) else 0f
        val dt = dtReal * speed.coerceIn(0.3f, 3f)
        val st = state
        val e = EXPR[st.ordinal]
        busy = st == EyeState.LISTENING || st == EyeState.UNDERSTANDING || st == EyeState.THINKING ||
            st == EyeState.SPEAKING || st == EyeState.ERROR || st == EyeState.ALERT
        if (st != lastState) { lastState = st; wanderT = 0f; fullRateFor = 1.5f }
        fullRateFor = max(0f, fullRateFor - dtReal)

        breathPhase = wrap(breathPhase + dt * TWO_PI / (if (st == EyeState.SLEEPING) 5.2f else 3.6f))
        wigglePhase = wrap(wigglePhase + dt * 16f)
        bobPhase = wrap(bobPhase + dt * 5f)
        scanPhase = wrap(scanPhase + dt * TWO_PI / 2.8f)
        dizzyPhase = wrap(dizzyPhase + dt * TWO_PI * 2f)

        // ---- mood and touch bookkeeping
        mood.update(dtReal)
        rubEnergy = max(0f, rubEnergy - (if (busy && !touching) 2.1f else 0.7f) * dtReal)
        petHold = max(0f, petHold - dtReal)
        startleT = max(0f, startleT - dtReal)
        val poking = pokeT[0] >= 0f || pokeT[1] >= 0f
        val reacting = touching || poking || rubEnergy > 0.05f || petHold > 0f || startleT > 0f
        busyTouch = if (busy && reacting) busyTouch + dtReal else max(0f, busyTouch - dtReal * 2f)
        // while the system is busy, touch reactions are weaker and fade out after about a second
        val gain = if (busy) 0.7f - 0.5f * smoothstep(0.6f, 1.4f, busyTouch) else 1f
        val moodGain = if (busy) 0.25f else 1f

        // ---- voice level
        val raw = when (st) { EyeState.SPEAKING, EyeState.ALERT -> ttsLevel; EyeState.LISTENING -> micLevel; else -> 0f }.coerceIn(0f, 1f)
        lvl += (raw - lvl) * (1f - exp(-dtReal / (if (raw > lvl) 0.03f else 0.11f)))
        if (st == EyeState.LISTENING) {
            val mic = micLevel
            // "loud" is relative to how this microphone usually reports speech
            if (mic > 0.3f) speechAvg += (mic - speechAvg) * (1f - exp(-dtReal / 8f))
            val shoutAt = max(SHOUT_LEVEL, min(speechAvg + 0.22f, 0.93f))
            loudT = if (mic >= shoutAt) min(0.3f, loudT + dtReal) else max(0f, loudT - dtReal * 2f)
            if (loudT >= SHOUT_SUSTAIN) flinchHold = 0.3f
            if (mic >= WHISPER_MIN && mic <= WHISPER_MAX) quietT = min(1.2f, quietT + dtReal)
            else if (mic > 0.3f || mic < 0.03f) quietT = max(0f, quietT - dtReal * 1.5f)
        } else {
            loudT = 0f
            quietT = max(0f, quietT - dtReal * 3f)
        }
        flinchHold = max(0f, flinchHold - dtReal)
        tFlinch = if (flinchHold > 0f) 1f else 0f
        // slam back fast, come forward again slowly
        if (tFlinch > flinchS.x) flinchS.tune(700f, 0.75f) else flinchS.tune(45f, 0.9f)
        tLean = if (st == EyeState.LISTENING && flinchHold <= 0f) smoothstep(0.45f, 0.9f, quietT) else 0f

        // ---- blink
        val restingLids = st == EyeState.SLEEPING || st == EyeState.MUTED
        if (blinkPhase < 0f) {
            if (!restingLids) {
                nextBlink -= dt
                if (nextBlink <= 0f) startBlink(slow = petS.x > 0.5f || chinS.x > 0.5f)
            }
        } else {
            blinkPhase += dt
            if (blinkPhase >= blinkClose + blinkHold + blinkOpen) {
                blinkPhase = -1f
                if (doubleQueued) { doubleQueued = false; blinkSecond = true; nextBlink = 0.09f + rng.nextFloat() * 0.05f } else scheduleBlink()
            }
        }
        val blink = blinkValue()

        // ---- poke timelines
        for (i in 0..1) if (pokeT[i] >= 0f) {
            pokeT[i] += dt
            if (pokeT[i] >= pokeDuration(i)) pokeT[i] = -1f
        }
        val lidL = pokeLid(0)
        val lidR = pokeLid(1)
        tHurt = if ((pokeT[0] >= 0f && lidL < 0.5f) || (pokeT[1] >= 0f && lidR < 0.5f)) 1f else 0f

        // ---- layer weights
        val m = mood.mood
        tAnnoy = if (m == Mood.ANNOYED) 0.55f + 0.45f * mood.grumpiness else 0f
        tSulk = if (m == Mood.SULKING) 1f else 0f
        tHappy = if (m == Mood.HAPPY) min(1f, mood.affection * 1.4f) else 0f
        val petting = petHold > 0f && rubEnergy < DIZZY_FROM
        tPet = if (petting && strokeZone == FaceZone.HEAD) 1f else 0f
        tChin = if (petting && strokeZone == FaceZone.CHIN) 1f else 0f
        tSide = if (petting && (strokeZone == FaceZone.LEFT_SIDE || strokeZone == FaceZone.RIGHT_SIDE)) 1f else 0f
        tCurious = if (touching && curious) 1f else 0f
        tDizzy = smoothstep(DIZZY_FROM, DIZZY_FULL, rubEnergy)
        tStartle = if (startleT > 0f) 1f else 0f
        tScan = if (st == EyeState.THINKING || st == EyeState.UNDERSTANDING) 1f else 0f
        tCoverL = if (dragging && overEye < 0) 1f else 0f
        tCoverR = if (dragging && overEye > 0) 1f else 0f
        tLiveGain = when (st) { EyeState.SPEAKING, EyeState.ALERT -> 0.16f; EyeState.LISTENING -> 0.10f; else -> 0f }
        tBreathAmp = when (st) { EyeState.SLEEPING -> 0.04f; EyeState.SPEAKING, EyeState.LISTENING -> 0f; else -> 0.015f }
        tErr = if (st == EyeState.ERROR) 1f else 0f
        tGrey = if (st == EyeState.DISCONNECTED || st == EyeState.MUTED) 1f else 0f

        val aW = annoyS.x * moodGain
        val sW = sulkS.x * moodGain
        val hW = happyS.x * moodGain
        val pW = petS.x * gain
        val cW = chinS.x * gain
        val sdW = sideS.x * gain
        val qW = curiousS.x * gain
        val dW = dizzyS.x * gain
        val hu = hurtS.x
        val f = flinchS.x.coerceIn(0f, 1.2f)
        val ln = leanS.x
        val stW = startleS.x.coerceIn(0f, 1.2f)
        // he follows the finger - unless he sulks, then he pointedly does not
        tFollow = if (touching) (if (curious) 1f else 0.8f) * (if (busy) 0.7f else 1f) * (1f - sulkS.x) else 0f
        if (wasDizzy && dW < 0.1f) blinkNow() // shake it off
        wasDizzy = dW > 0.3f

        // ---- gaze
        wanderT -= dt
        if (wanderT <= 0f) {
            val calm = st == EyeState.LISTENING || st == EyeState.SPEAKING || st == EyeState.SLEEPING || st == EyeState.MUTED
            wanderX = if (calm) rng.nextFloat() * 0.2f - 0.1f else rng.nextFloat() * 0.9f - 0.45f
            wanderY = if (calm) 0f else rng.nextFloat() * 0.4f - 0.2f
            wanderT = 1.4f + rng.nextFloat() * 2.8f
        }
        saccadeT -= dt
        if (saccadeT <= 0f) { // micro saccade: a tiny, quick correction of the gaze
            val on = st != EyeState.SLEEPING && st != EyeState.MUTED
            microX = if (on) (rng.nextFloat() - 0.5f) * 0.09f else 0f
            microY = if (on) (rng.nextFloat() - 0.5f) * 0.06f else 0f
            saccadeT = 0.5f + rng.nextFloat() * 1.8f
        }
        var gx = wanderX + microX
        var gy = wanderY + microY + e.gazeY
        gx = lerp(gx, sin(scanPhase) * 0.35f + microX, scanS.x)
        gx += 0.12f * ln
        gx = lerp(gx, sulkDir * 0.9f, sW)
        gy = lerp(gy, 0.45f, sW)
        val fw = followS.x
        gx = lerp(gx, (fingerX / 1.4f).coerceIn(-1f, 1f), fw)
        gy = lerp(gy, (fingerY / 1.1f).coerceIn(-1f, 1f) * 0.9f, fw)
        tGazeX = gx
        tGazeY = gy
        // drifting is lazy, following a finger is quick
        val gazeK = 80f + 180f * fw
        gazeXS.tune(gazeK, 0.85f); gazeYS.tune(gazeK, 0.85f)

        // ---- expression targets: system state first, then the layers on top
        var open = e.open
        var scale = e.scale
        var squash = e.squash
        var tilt = e.tilt
        var sm = e.smile
        var lid = 0f
        var slant = 0f
        var offX = 0f
        var offY = 0f
        var rot = 0f
        var glowT = e.glow * (if (dim) 0.35f else 1f)
        val fingerSide = (fingerX * 2f).coerceIn(-1f, 1f)
        val sideDir = if (strokeZone == FaceZone.LEFT_SIDE) -1f else 1f

        // mood: annoyed = stern slanted lids, sulking = heavy flat lids and a turned-away gaze
        lid += 0.30f * aW + 0.44f * sW
        slant -= (13f + 9f * mood.grumpiness) * aW
        scale *= 1f - 0.03f * aW - 0.07f * sW
        open *= 1f - 0.12f * sW
        glowT *= (1f - 0.18f * sW) * (1f + 0.08f * hW)
        offY += 0.05f * sW
        sm += 0.28f * hW
        scale *= 1f + 0.02f * hW
        // petting the head: happy closed eyes ( ^ ^ )
        sm = lerp(sm, 1f, pW); open = lerp(open, 0.5f, pW); lid *= 1f - pW
        scale *= 1f + 0.03f * pW; offY -= 0.03f * pW
        // under the chin: happy squint, leaning into the hand (the wiggle is added after the springs)
        sm = lerp(sm, 0.8f, cW); open = lerp(open, 0.68f, cW); lid *= 1f - cW; offY += 0.03f * cW
        // cheek: leans towards the hand
        sm = lerp(sm, 0.55f, sdW); open = lerp(open, 0.8f, sdW)
        offX += sideDir * 0.07f * sdW; rot += sideDir * 3.5f * sdW
        // long press: curious, head tilted towards the finger
        scale *= 1f + 0.06f * qW; open = lerp(open, 1f, qW); lid *= 1f - 0.6f * qW
        rot += fingerSide * 3.5f * qW
        // dizzy / giggly
        open = lerp(open, 0.85f, dW); sm += max(0f, 0.4f - sm) * dW; lid *= 1f - dW
        // hurt (an eye was poked): the other eye winces along
        tilt += 9f * hu; scale *= 1f - 0.05f * hu; open *= 1f - 0.3f * hu
        // shouted at: pull back, squeeze the eyes; whispered to: come closer
        scale *= (1f - 0.2f * f) * (1f + 0.09f * ln)
        open *= 1f - 0.5f * f
        squash *= 1f - 0.1f * f
        offY += -0.10f * f + 0.04f * ln
        tilt += 7f * f
        rot += 3f * ln
        // startled
        open = lerp(open, 1f, min(1f, stW)); scale *= 1f + 0.05f * stW; lid *= 1f - min(1f, stW)

        tOpen = open; tScale = scale; tSquash = squash; tTilt = tilt; tSmile = sm; tAsym = e.asym
        tLid = lid; tSlant = slant; tOffX = offX; tOffY = offY; tRot = rot; tGlow = glowT

        if (first) {
            first = false
            openS.snap(tOpen); scaleS.snap(tScale); squashS.snap(tSquash); tiltS.snap(tTilt)
            smileS.snap(tSmile); asymS.snap(tAsym); glowS.snap(tGlow); gazeYS.snap(tGazeY)
            errS.snap(tErr); greyS.snap(tGrey); scanS.snap(tScan); breathAmpS.snap(tBreathAmp)
        }

        // ---- integrate
        var left = dt
        while (left > 0f) {
            val h = min(left, SUBSTEP)
            left -= h
            openS.step(tOpen, h); scaleS.step(tScale, h); squashS.step(tSquash, h); tiltS.step(tTilt, h)
            smileS.step(tSmile, h); asymS.step(tAsym, h); lidS.step(tLid, h); slantS.step(tSlant, h)
            glowS.step(tGlow, h); offXS.step(tOffX, h); offYS.step(tOffY, h); rotS.step(tRot, h)
            gazeXS.step(tGazeX, h); gazeYS.step(tGazeY, h); errS.step(tErr, h); greyS.step(tGrey, h)
            annoyS.step(tAnnoy, h); sulkS.step(tSulk, h); happyS.step(tHappy, h); petS.step(tPet, h)
            chinS.step(tChin, h); sideS.step(tSide, h); curiousS.step(tCurious, h); dizzyS.step(tDizzy, h)
            hurtS.step(tHurt, h); followS.step(tFollow, h); scanS.step(tScan, h); flinchS.step(tFlinch, h)
            leanS.step(tLean, h); startleS.step(tStartle, h); liveGainS.step(tLiveGain, h)
            breathAmpS.step(tBreathAmp, h); coverLS.step(tCoverL, h); coverRS.step(tCoverR, h)
        }

        // ---- outputs: spring values plus the periodic motion (kept out of the springs so it stays crisp)
        val breath = sin(breathPhase) * 0.5f + 0.5f
        val live = lvl * liveGainS.x + breath * breathAmpS.x
        val dz = dizzyS.x * gain
        val wiggle = chinS.x * gain
        val sq = max(0.6f, squashS.x * (1f + 0.07f * sin(dizzyPhase * 2f) * dz))
        val sc = scaleS.x
        val gzX = gazeXS.x
        val gzY = gazeYS.x
        val curiousNow = curiousS.x * gain
        val bob = sin(bobPhase) * 0.012f * happyS.x * moodGain
        smile = smileS.x.coerceIn(0f, 1f)
        faceRot = rotS.x + sin(wigglePhase) * 4.5f * wiggle
        glow = glowS.x
        errorMix = errS.x.coerceIn(0f, 1f)
        greyMix = greyS.x.coerceIn(0f, 1f)
        val lidOut = lidS.x.coerceIn(0f, 0.8f)
        for (i in 0..1) {
            val side = if (i == 0) -1f else 1f
            val pl = if (i == 0) lidL else lidR
            val squeeze = 1f - pl
            val cover = (if (i == 0) coverLS.x else coverRS.x).coerceIn(0f, 1f)
            val ph = dizzyPhase * side + (if (i == 0) 0f else PI_F)
            var sz = 1f - max(0f, asymS.x * side) * 0.25f
            sz *= 1f - 0.06f * gzX * side                    // a hint of perspective when looking sideways
            sz *= 1f + 0.10f * sin(ph) * dz
            sz *= 1f + 0.06f * curiousNow * side * fingerSide // the eye nearer to the finger opens wider
            eyeW[i] = sc * (1f + live * 0.4f) / sq * sz * (1f + 0.12f * squeeze)
            eyeH[i] = sc * sq * (1f + live) * sz
            eyeOpen[i] = (openS.x * blink * pl * (1f - 0.7f * cover)).coerceIn(0.03f, 1f)
            eyeTilt[i] = tiltS.x * side - side * 12f * squeeze + sin(ph) * 13f * dz
            eyeLid[i] = lidOut
            eyeSlant[i] = slantS.x * side + 10f * hu * side
            eyeX[i] = offXS.x + gzX * 0.35f + cos(ph) * 0.06f * dz + cos(wigglePhase) * 0.025f * wiggle
            eyeY[i] = offYS.x + gzY * 0.30f + sin(ph) * 0.06f * dz + bob
        }

        frame++
        val resting = restingLids && !reacting && fullRateFor <= 0f && mood.mood == Mood.CALM
        return !resting || frame % 3 == 0
    }

    // =========================================================================================
    // Blink and poke timelines
    // =========================================================================================

    private fun scheduleBlink() {
        nextBlink = (2f + rng.nextFloat() * 4f) * (if (mood.mood == Mood.ANNOYED) 1.4f else 1f)
    }

    private fun startBlink(slow: Boolean) {
        blinkPhase = 0f
        if (slow) { // the slow, content blink of someone being petted
            blinkClose = 0.22f; blinkHold = 0.25f; blinkOpen = 0.38f; doubleQueued = false
        } else {
            blinkClose = 0.065f; blinkHold = 0.025f; blinkOpen = 0.11f
            doubleQueued = !blinkSecond && (forceDouble || rng.nextFloat() < 0.15f)
        }
        blinkSecond = false; forceDouble = false
    }

    /** An immediate reflex blink (poke, shaking off dizziness). */
    private fun blinkNow() {
        if (blinkPhase < 0f) { blinkPhase = 0f; blinkClose = 0.045f; blinkHold = 0.03f; blinkOpen = 0.12f; doubleQueued = false }
    }

    private fun blinkValue(): Float {
        val p = blinkPhase
        if (p < 0f) return 1f
        return when {
            p < blinkClose -> 1f - smooth(p / blinkClose) * (1f - BLINK_FLOOR)
            p < blinkClose + blinkHold -> BLINK_FLOOR
            else -> BLINK_FLOOR + easeOut(((p - blinkClose - blinkHold) / blinkOpen).coerceIn(0f, 1f)) * (1f - BLINK_FLOOR)
        }
    }

    private fun pokeDuration(i: Int) = POKE_CLOSE + pokeHold[i] +
        (if (pokeQuick[i]) 0.16f + 0.08f + 0.3f else POKE_PEEK + POKE_PEEK_HOLD + POKE_OPEN)

    /** Lid factor of a poked eye: slams shut, stays shut, peeks, then opens fully. 1 when not poked. */
    private fun pokeLid(i: Int): Float {
        var t = pokeT[i]
        if (t < 0f) return 1f
        val quick = pokeQuick[i]
        val peek = if (quick) 0.16f else POKE_PEEK
        val peekHold = if (quick) 0.08f else POKE_PEEK_HOLD
        val open = if (quick) 0.3f else POKE_OPEN
        if (t < POKE_CLOSE) return pokeFrom[i] * (1f - easeOut(t / POKE_CLOSE))
        t -= POKE_CLOSE
        if (t < pokeHold[i]) return 0f
        t -= pokeHold[i]
        if (t < peek) return PEEK * smooth(t / peek)
        t -= peek
        if (t < peekHold) return PEEK
        t -= peekHold
        return PEEK + (1f - PEEK) * smooth((t / open).coerceIn(0f, 1f))
    }

    companion object {
        /** Mic level (0..1) from which a sustained sound counts as shouting. */
        const val SHOUT_LEVEL = 0.7f
        const val SHOUT_SUSTAIN = 0.15f
        /** Mic level band that counts as whispering when it lasts. */
        const val WHISPER_MIN = 0.05f
        const val WHISPER_MAX = 0.22f

        private const val TWO_PI = 6.2831855f
        private const val PI_F = 3.1415927f
        private const val SUBSTEP = 0.008f
        private const val SEGMENT = 0.04f     // stroke analysis granularity, in eye widths
        private const val RUB_MAX = 1.8f
        private const val DIZZY_FROM = 0.7f
        private const val DIZZY_FULL = 1.3f
        private const val BLINK_FLOOR = 0.04f
        private const val POKE_CLOSE = 0.045f
        private const val POKE_PEEK = 0.28f
        private const val POKE_PEEK_HOLD = 0.32f
        private const val POKE_OPEN = 0.5f
        private const val PEEK = 0.32f

        private val EXPR: Array<Expr> = EyeState.values().map { exprFor(it) }.toTypedArray()

        private fun wrap(p: Float) = if (p > TWO_PI) p - TWO_PI else p
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        private fun smooth(u: Float) = u * u * (3f - 2f * u)
        private fun easeOut(u: Float) = 1f - (1f - u) * (1f - u)
        private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val u = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return u * u * (3f - 2f * u)
        }
    }
}
