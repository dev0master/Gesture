package com.imaa.gestures.gesture

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns hand landmarks into a steady, smooth cursor position in screen pixels.
 * Same model as the Windows app (desktop/imaa/pointer.py):
 *
 *  - Tracks the index finger's **base knuckle** (landmark 5), not its tip. The
 *    tip travels when you pinch to tap; the knuckle barely moves, so tapping
 *    no longer drags the cursor.
 *  - **Relative motion measured in palm lengths**: the same physical motion
 *    moves the cursor the same distance whether the hand is close to the
 *    camera or far from it. Like a touchpad, the cursor stays where it is when
 *    the hand leaves the frame and continues from there.
 *  - **One Euro filter + dead band** remove landmark jitter at rest without
 *    lagging deliberate fast moves; speed-based acceleration gives precision
 *    when slow and reach when fast.
 *  - **Tap lock**: the cursor freezes once the fingers start to close, rewinds
 *    to where it was before the pinch began, and stays frozen briefly after
 *    release so opening the fingers doesn't nudge it.
 *
 * Not thread-safe: call from the landmarker's result thread only ([speed] may
 * be changed from any thread).
 */
class PointerController(
    screenWidth: Int,
    screenHeight: Int,
    speed: Float = 1f,
) {
    @Volatile
    var speed: Float = speed

    var screenWidth: Int = screenWidth
        private set
    var screenHeight: Int = screenHeight
        private set

    var x: Float = screenWidth / 2f
        private set
    var y: Float = screenHeight / 2f
        private set

    /** True while the cursor is locked for a tap. */
    var frozen: Boolean = false
        private set

    private val filterX = OneEuroFilter(FILTER_MIN_CUTOFF, FILTER_BETA, FILTER_D_CUTOFF)
    private val filterY = OneEuroFilter(FILTER_MIN_CUTOFF, FILTER_BETA, FILTER_D_CUTOFF)
    private var size: Float = -1f
    private var anchorX = 0f
    private var anchorY = 0f
    private var tracking = false
    private var prevMs = 0L
    private var wasPressed = false
    private var releasedAtMs = Long.MIN_VALUE / 2
    private val history = ArrayDeque<Sample>()

    fun setScreenSize(width: Int, height: Int) {
        if (width == screenWidth && height == screenHeight) return
        // Keep the cursor at the same relative spot (e.g. after rotation).
        x = x / screenWidth.coerceAtLeast(1) * width
        y = y / screenHeight.coerceAtLeast(1) * height
        screenWidth = width
        screenHeight = height
        clampToScreen()
        history.clear()
    }

    /** Hand left the frame: forget motion state, keep the cursor where it is. */
    fun handLost() {
        filterX.reset()
        filterY.reset()
        size = -1f
        tracking = false
        wasPressed = false
        frozen = false
        history.clear()
    }

    /**
     * Feeds one frame. [aspect] is image width / height of the frame the
     * landmarks came from; [pressed] is the gesture detector's pinch state.
     */
    fun update(lm: List<NormalizedLandmark>, aspect: Float, pressed: Boolean, nowMs: Long) {
        val t = nowMs / 1000.0
        val rawSize = handSize(lm, aspect)
        size = if (size < 0f) rawSize else size + SIZE_SMOOTHING * (rawSize - size)

        // Mirror X: the front-camera image is not mirrored, the user's view is.
        val px = (1f - lm[INDEX_MCP].x()) * aspect
        val py = lm[INDEX_MCP].y()
        val fx = filterX.filter(px, t, size)
        val fy = filterY.filter(py, t, size)
        val ratio = pinchRatio(lm)

        if (!tracking) {
            anchorX = fx
            anchorY = fy
            prevMs = nowMs
            tracking = true
            record(nowMs, ratio)
            return
        }

        // Dead band in image units (radius scales with hand size, with a floor
        // for small/far hands). Only the anchor's *movement* is divided by
        // hand size, so a noisy size estimate never creates motion by itself.
        val dx = fx - anchorX
        val dy = fy - anchorY
        val dist = hypot(dx, dy)
        val band = max(DEAD_BAND * size, DEAD_BAND_MIN)
        var moveX = 0f
        var moveY = 0f
        if (dist > band) {
            val k = (dist - band) / dist
            anchorX += dx * k
            anchorY += dy * k
            moveX = dx * k / size
            moveY = dy * k / size
        }
        val dt = ((nowMs - prevMs).coerceAtLeast(1L)) / 1000f
        prevMs = nowMs
        val palmsPerSecond = hypot(moveX, moveY) / dt

        if (pressed && !wasPressed) rewind(nowMs)
        if (wasPressed && !pressed) releasedAtMs = nowMs
        wasPressed = pressed

        frozen = pressed || ratio < FREEZE_RATIO || nowMs - releasedAtMs < RELEASE_HOLD_MS
        if (!frozen && (moveX != 0f || moveY != 0f)) {
            val accel = (ACCEL_MIN + ACCEL_SLOPE * palmsPerSecond).coerceIn(ACCEL_MIN, ACCEL_MAX)
            // Same gain on both axes, based on the screen's area so a tall
            // phone screen isn't twice as sensitive vertically.
            val gain = sqrt(screenWidth.toFloat() * screenHeight) * BASE_GAIN * speed * accel
            x += moveX * gain
            y += moveY * gain
            clampToScreen()
        }
        record(nowMs, ratio)
    }

    private fun clampToScreen() {
        x = x.coerceIn(0f, (screenWidth - 1).coerceAtLeast(0).toFloat())
        y = y.coerceIn(0f, (screenHeight - 1).coerceAtLeast(0).toFloat())
    }

    private fun record(nowMs: Long, ratio: Float) {
        history.addLast(Sample(nowMs, x, y, ratio))
        while (history.isNotEmpty() && nowMs - history.first().timeMs > REWIND_WINDOW_MS) {
            history.removeFirst()
        }
    }

    /** On pinch start, go back to where the cursor was while the hand was open. */
    private fun rewind(nowMs: Long) {
        val open = history.lastOrNull { it.ratio > OPEN_RATIO && nowMs - it.timeMs <= REWIND_WINDOW_MS }
            ?: return
        x = open.x
        y = open.y
    }

    private data class Sample(val timeMs: Long, val x: Float, val y: Float, val ratio: Float)

    companion object {
        private const val WRIST = 0
        private const val THUMB_TIP = 4
        private const val INDEX_MCP = 5
        private const val INDEX_TIP = 8
        private const val MIDDLE_MCP = 9
        private const val PINKY_MCP = 17

        /** Freeze once thumb–index distance < this × hand size (tap fires at 0.28). */
        const val FREEZE_RATIO = 0.40f
        /** Rewind target: last moment the hand was clearly open. */
        const val OPEN_RATIO = 0.50f
        const val REWIND_WINDOW_MS = 500L
        const val RELEASE_HOLD_MS = 250L

        /** Dead band: fraction of palm length, floored at ~4 px of a 640 px-tall frame. */
        const val DEAD_BAND = 0.02f
        const val DEAD_BAND_MIN = 4f / 640f
        const val FILTER_MIN_CUTOFF = 1.0f
        const val FILTER_BETA = 0.8f
        const val FILTER_D_CUTOFF = 1.0f

        /** Cursor pixels per palm length at speed 1.0, as a fraction of sqrt(screen area). */
        const val BASE_GAIN = 1f / 1.8f
        const val ACCEL_MIN = 0.4f
        const val ACCEL_SLOPE = 0.5f
        const val ACCEL_MAX = 2.2f
        private const val SIZE_SMOOTHING = 0.15f

        private fun dist(a: NormalizedLandmark, b: NormalizedLandmark, aspect: Float): Float =
            hypot((a.x() - b.x()) * aspect, a.y() - b.y())

        /** Palm length in image-height units, robust to the hand turning sideways. */
        fun handSize(lm: List<NormalizedLandmark>, aspect: Float): Float {
            val length = dist(lm[WRIST], lm[MIDDLE_MCP], aspect)
            val width = dist(lm[INDEX_MCP], lm[PINKY_MCP], aspect) * 1.25f
            return max(max(length, width), 1e-4f)
        }

        /** Same measure as [GestureDetector]: thumb–index tip over wrist–middle knuckle. */
        fun pinchRatio(lm: List<NormalizedLandmark>): Float =
            dist(lm[THUMB_TIP], lm[INDEX_TIP], 1f) /
                dist(lm[WRIST], lm[MIDDLE_MCP], 1f).coerceAtLeast(1e-3f)
    }
}

/**
 * One Euro filter (Casiez et al., 2012). [filter]'s `scale` normalizes the
 * speed term so `beta` is expressed in palm lengths per second.
 */
class OneEuroFilter(
    private val minCutoff: Float,
    private val beta: Float,
    private val dCutoff: Float,
) {
    private var hasValue = false
    private var value = 0f
    private var derivative = 0f
    private var lastT = 0.0

    fun reset() {
        hasValue = false
        derivative = 0f
    }

    fun filter(x: Float, tSeconds: Double, scale: Float = 1f): Float {
        if (!hasValue) {
            hasValue = true
            value = x
            lastT = tSeconds
            return x
        }
        val dt = max(tSeconds - lastT, 1e-3).toFloat()
        lastT = tSeconds
        val dx = (x - value) / dt
        derivative += alpha(dCutoff, dt) * (dx - derivative)
        val cutoff = minCutoff + beta * abs(derivative) / max(scale, 1e-6f)
        value += alpha(cutoff, dt) * (x - value)
        return value
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * Math.PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }
}
