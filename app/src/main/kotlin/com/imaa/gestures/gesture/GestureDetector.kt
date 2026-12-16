package com.imaa.gestures.gesture

import android.os.SystemClock
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Spatial-Touch-style gesture recognizer.
 *
 * Two independent pinch kinds run in parallel:
 *   PRIMARY   = thumb (4) + index  (8)
 *   SECONDARY = thumb (4) + middle (12)
 *
 * Each kind owns a state machine:
 *   Idle ──pinch close──► Pressing
 *   Pressing ──quick release──► (emit Tap / SecondaryTap) Idle
 *   Pressing ──held ≥ LONG_PRESS_MS──► (emit LongPress, primary only) Consumed
 *   Pressing ──movement past activation threshold──► Dragging
 *   Dragging ──release──► (emit DragEnd) Idle
 *
 * Disambiguation: a kind only fires when its pinch ratio is below the threshold
 * AND lower than the other kind's ratio by at least PINCH_MARGIN. Once one kind
 * leaves Idle, the other is locked out until it returns to Idle.
 *
 * Pointer mode:
 *   ANCHORED — cursor only visible during a press / drag (existing behaviour);
 *              the press anchor is rewound to the most recent open-hand frame
 *              so the click target sticks where the user was aiming.
 *   FREE     — cursor follows the index fingertip continuously, smoothed by a
 *              One-Euro filter. Visible whenever 21 landmarks are present.
 */
class GestureDetector(
    /**
     * Landmark whose stillness gates a tap. 8 (index tip) is the original
     * behavior; the service uses 5 (index knuckle), which stays still while
     * the fingers pinch.
     */
    private val pointerLandmark: Int = 8,
    /**
     * If set, the stillness threshold is this fraction of hand size instead
     * of the fixed [STABILITY_THRESHOLD], so it behaves the same near or far.
     */
    private val stabilityRelative: Float? = null,
) {

    // ---- Tunables, mutable so settings can push live updates ----
    @Volatile var pointerMode: PointerMode = PointerMode.ANCHORED
        set(value) {
            if (field != value) {
                field = value
                resetFreeFilters()
            }
        }
    @Volatile var dragActivationNorm: Float = DEFAULT_DRAG_ACTIVATION_NORM
    fun setFreeSmoothingBeta(beta: Float) {
        xFilter.beta = beta
        yFilter.beta = beta
    }

    // ---- Per-kind state ----
    private val primary = KindState(PinchKind.PRIMARY)
    private val secondary = KindState(PinchKind.SECONDARY)

    // Cursor anchor: rolling buffer of recent fingertip samples.
    private val tipBuffer = ArrayDeque<TipSample>()

    // ---- Flick state ----
    private var flickState: FlickState = FlickState.Idle
    private var flickCooldownStartedAtMs: Long = 0L
    private val flickHistory = ArrayDeque<FlickSample>()

    // ---- Back state (pinky-only pose 🤙 held for a threshold) ----
    private var backHeldSinceMs: Long? = null
    private var lastBackAtMs: Long = 0L

<<<<<<< HEAD
    // ---- Free-mode smoothing ----
    private val xFilter = OneEuroFilter()
    private val yFilter = OneEuroFilter()
    private var lastHandSeenAtMs: Long = 0L

    // Single-event-per-frame queue. The detector emits at most one event per
    // process() call to keep downstream consumers (the SharedFlow with capacity
    // 4) from overflowing during fast drags.
    private var pendingEvent: GestureEvent? = null

    fun process(landmarks: List<NormalizedLandmark>): Result {
        val now = SystemClock.uptimeMillis()

        if (landmarks.size < 21) {
            // Hand is gone. Force-release any active drags so downstream stops
            // continuous loops, and clear transient buffers.
            val event = forceReleaseAll(now)
            if (now - lastHandSeenAtMs > FREE_FILTER_RESET_MS) resetFreeFilters()
            tipBuffer.clear()
            flickHistory.clear()
            backHeldSinceMs = null
            // Don't reset Cooldown — if the user pulled their hand away
            // mid-cooldown, we still want to honour the cooldown when they return.
            if (flickState == FlickState.Armed) flickState = FlickState.Idle
            return Result(cursor = null, handVisible = false, event = event)
        }
        lastHandSeenAtMs = now

=======
    fun process(
        landmarks: List<NormalizedLandmark>,
        now: Long = SystemClock.uptimeMillis(),
    ): Result {
        if (landmarks.size < 21) {
            var event: GestureEvent? = null
            if (rockerState != RockerState.Inactive &&
                now - rockerLastPoseSeenMs > ROCKER_TIMEOUT_MS
            ) {
                val wasScrolling = rockerState == RockerState.ScrollUp ||
                    rockerState == RockerState.ScrollDown
                rockerState = RockerState.Inactive
                if (wasScrolling) event = GestureEvent.ScrollStop
            }
            resetTransientState()
            return Result(cursor = null, event = event)
        }

>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
        val wrist = landmarks[0]
        val middleMcp = landmarks[9]
        val handSize = distance(wrist, middleMcp).coerceAtLeast(0.001f)

        val thumbTip = landmarks[4]
<<<<<<< HEAD
        val indexTip = landmarks[8]
        val middleTip = landmarks[12]
        val fingerX = indexTip.x()
        val fingerY = indexTip.y()
=======
        val fingerX = landmarks[pointerLandmark].x()
        val fingerY = landmarks[pointerLandmark].y()
        val stabilityThreshold = stabilityRelative?.let { it * handSize } ?: STABILITY_THRESHOLD
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6

        val primaryRatio = distance(thumbTip, indexTip) / handSize
        val secondaryRatio = distance(thumbTip, middleTip) / handSize

        // Roll the open-hand buffer using the loosest of the two ratios so the
        // anchor only freezes when BOTH possible pinches are still open.
        val openRatio = if (primaryRatio < secondaryRatio) secondaryRatio else primaryRatio
        tipBuffer.addLast(TipSample(now, fingerX, fingerY, openRatio))
        while (tipBuffer.isNotEmpty() && now - tipBuffer.first().timeMs > TIP_BUFFER_MS) {
            tipBuffer.removeFirst()
        }

        val lastOpenSample = tipBuffer.lastOrNull { it.pinchRatio > PINCH_OPEN_RATIO }
        val anchorX = lastOpenSample?.x ?: fingerX
        val anchorY = lastOpenSample?.y ?: fingerY

        // Margin-based disambiguation. A kind is "active this frame" only if its
        // ratio is sub-threshold AND beats the other ratio by PINCH_MARGIN.
        val primaryActive = primaryRatio < PINCH_RATIO_THRESHOLD &&
            (secondaryRatio - primaryRatio) > PINCH_MARGIN
        val secondaryActive = secondaryRatio < PINCH_RATIO_THRESHOLD &&
            (primaryRatio - secondaryRatio) > PINCH_MARGIN

<<<<<<< HEAD
        // Lock-once-engaged: only one kind can hold non-Idle phase at a time.
        val primaryLocksOut = primary.phase != PressPhase.Idle
        val secondaryLocksOut = secondary.phase != PressPhase.Idle
=======
        // ---------- Press state machine (Tap / LongPress) ----------
        when (pressState) {
            PressPhase.Idle -> {
                // Freeze the visible cursor as soon as the fingers start
                // closing — even before the pinch threshold is hit — so the
                // dot doesn't drift while the user is trying to click.
                if (handIsClosing) {
                    cursorX = anchorX
                    cursorY = anchorY
                }
                // Four gates against accidental clicks:
                //   1. pinch confirmed (ratio < threshold)
                //   2. hand has been still for STABILITY_WINDOW_MS (no clicks while moving)
                //   3. index finger isn't fully curled (rejects fist-like poses)
                //   4. rearm cooldown after the previous press
                if (isPinching &&
                    isCursorStable(now, stabilityThreshold) &&
                    isIndexNotCurled(landmarks, wrist) &&
                    now - lastPressEndedAtMs > REARM_COOLDOWN_MS
                ) {
                    pressState = PressPhase.Pressing
                    pressStartedAtMs = now
                    pressedX = anchorX
                    pressedY = anchorY
                    cursorIsPressed = true
                    cursorX = pressedX
                    cursorY = pressedY
                }
            }
            PressPhase.Pressing -> {
                cursorIsPressed = true
                cursorX = pressedX
                cursorY = pressedY
                val held = now - pressStartedAtMs
                if (!isPinching) {
                    // Suppress flicker-pinches: only register Tap if the
                    // pinch was held at least MIN_TAP_HOLD_MS.
                    if (held >= MIN_TAP_HOLD_MS) {
                        event = GestureEvent.Tap(pressedX, pressedY)
                    }
                    pressState = PressPhase.Idle
                    lastPressEndedAtMs = now
                    cursorIsPressed = false
                    cursorX = fingerX
                    cursorY = fingerY
                } else if (held >= LONG_PRESS_THRESHOLD_MS) {
                    event = GestureEvent.LongPress(pressedX, pressedY)
                    pressState = PressPhase.Consumed
                }
            }
            PressPhase.Consumed -> {
                cursorIsPressed = isPinching
                cursorX = pressedX
                cursorY = pressedY
                if (!isPinching) {
                    pressState = PressPhase.Idle
                    lastPressEndedAtMs = now
                    cursorIsPressed = false
                    cursorX = fingerX
                    cursorY = fingerY
                }
            }
        }
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6

        pendingEvent = null

        // ---- PRIMARY ----
        val primaryPressed = updateKind(
            state = primary,
            isPinching = primaryActive && !secondaryLocksOut,
            now = now,
            fingerX = fingerX,
            fingerY = fingerY,
            anchorX = anchorX,
            anchorY = anchorY,
            landmarks = landmarks,
            wrist = wrist,
            allowLongPress = true,
        )

        // ---- SECONDARY ----
        val secondaryPressed = updateKind(
            state = secondary,
            isPinching = secondaryActive && !primaryLocksOut,
            now = now,
            fingerX = fingerX,
            fingerY = fingerY,
            anchorX = anchorX,
            anchorY = anchorY,
            landmarks = landmarks,
            wrist = wrist,
            allowLongPress = false,
        )

        // ---- Flick + Back detection (only when no pinch is active) ----
        if (primary.phase == PressPhase.Idle && secondary.phase == PressPhase.Idle) {
            updateFlick(landmarks, fingerX, fingerY, now)
            // Back runs only if Flick didn't already fire this frame.
            if (pendingEvent == null) updateBack(landmarks, now)
        } else {
            // A pinch took over → drop any in-flight flick tracking.
            flickState = FlickState.Idle
            flickHistory.clear()
            backHeldSinceMs = null
        }

        // ---- Cursor for this frame ----
        val cursor = buildCursor(
            primaryPressed = primaryPressed,
            secondaryPressed = secondaryPressed,
            fingerX = fingerX,
            fingerY = fingerY,
            anchorX = anchorX,
            anchorY = anchorY,
            primaryRatio = primaryRatio,
            secondaryRatio = secondaryRatio,
            now = now,
        )

        return Result(cursor = cursor, handVisible = true, event = pendingEvent)
    }

    /**
     * Mid-air flick detection.
     *
     * Pose determines DIRECTION (pointing ☝️ → UP, victory ✌️ → DOWN).
     * Motion gates: total displacement on Y must exceed FLICK_MIN_DISPLACEMENT_NORM
     * AND peak per-frame velocity must exceed FLICK_MIN_VELOCITY_NORM_PER_S, both
     * measured over a sliding FLICK_WINDOW_MS window. The Y motion must also be
     * the dominant axis (mostly-vertical gate) so a sideways wave doesn't trigger.
     *
     * Sign of displacement is matched to the pose: pointing must show NEGATIVE
     * Δy (image y goes up = negative), victory must show POSITIVE Δy. This
     * implements the user-confirmed "real downward motion for two-finger flick"
     * — the same upward motion with a victory pose will NOT fire.
     */
<<<<<<< HEAD
    private fun updateFlick(
        landmarks: List<NormalizedLandmark>,
        fingerX: Float,
        fingerY: Float,
        now: Long,
    ) {
        // Cooldown blocks any new fire until elapsed.
        if (flickState == FlickState.Cooldown) {
            if (now - flickCooldownStartedAtMs < FLICK_COOLDOWN_MS) return
            flickState = FlickState.Idle
        }

        val pointing = isPointingPose(landmarks)
        val victory = isVictoryPose(landmarks)
        if (!pointing && !victory) {
            flickState = FlickState.Idle
            flickHistory.clear()
            return
        }

        // First frame after entering a valid pose: arm and reset history.
        if (flickState == FlickState.Idle) {
            flickState = FlickState.Armed
            flickHistory.clear()
        }

        flickHistory.addLast(FlickSample(now, fingerX, fingerY))
        while (flickHistory.isNotEmpty() && now - flickHistory.first().timeMs > FLICK_WINDOW_MS) {
            flickHistory.removeFirst()
        }
        if (flickHistory.size < 3) return

        val first = flickHistory.first()
        val last = flickHistory.last()
        val totalDx = last.x - first.x
        val totalDy = last.y - first.y
        val absDx = abs(totalDx)
        val absDy = abs(totalDy)

        // Mostly-vertical: Δy must dominate Δx.
        if (absDy < FLICK_DIRECTION_RATIO * absDx) return

        // Direction must match pose.
        val isUpFlick = pointing && totalDy < -FLICK_MIN_DISPLACEMENT_NORM
        val isDownFlick = victory && totalDy > FLICK_MIN_DISPLACEMENT_NORM
        if (!isUpFlick && !isDownFlick) return

        // Peak per-frame velocity in normalized units per second.
        var peakVel = 0f
        var prev: FlickSample? = null
        for (sample in flickHistory) {
            val p = prev
            if (p != null) {
                val dt = ((sample.timeMs - p.timeMs).coerceAtLeast(1L)) / 1000f
                val v = abs((sample.y - p.y) / dt)
                if (v > peakVel) peakVel = v
            }
            prev = sample
        }
        if (peakVel < FLICK_MIN_VELOCITY_NORM_PER_S) return

        // All gates passed → fire.
        if (pendingEvent == null) {
            pendingEvent = GestureEvent.Flick(
                if (isUpFlick) FlickDirection.UP else FlickDirection.DOWN
            )
        }
        flickState = FlickState.Cooldown
        flickCooldownStartedAtMs = now
        flickHistory.clear()
    }

    /** Returns true if this kind reports a "pressed" cursor for this frame. */
    private fun updateKind(
        state: KindState,
        isPinching: Boolean,
        now: Long,
        fingerX: Float,
        fingerY: Float,
        anchorX: Float,
        anchorY: Float,
        landmarks: List<NormalizedLandmark>,
        wrist: NormalizedLandmark,
        allowLongPress: Boolean,
    ): Boolean {
        return when (state.phase) {
            PressPhase.Idle -> {
                if (isPinching &&
                    isCursorStable(now) &&
                    isIndexNotCurled(landmarks, wrist) &&
                    now - state.lastEndedAtMs > REARM_COOLDOWN_MS
                ) {
                    state.phase = PressPhase.Pressing
                    state.startedAtMs = now
                    state.anchorX = anchorX
                    state.anchorY = anchorY
                    state.lockedAxis = null
                    state.lastDeltaSentNorm = 0f
                    true
                } else {
                    false
                }
            }
            PressPhase.Pressing -> {
                if (!isPinching) {
                    val held = now - state.startedAtMs
                    if (held >= MIN_TAP_HOLD_MS && pendingEvent == null) {
                        pendingEvent = when (state.kind) {
                            PinchKind.PRIMARY -> GestureEvent.Tap(state.anchorX, state.anchorY)
                            PinchKind.SECONDARY -> GestureEvent.SecondaryTap
                        }
                    }
                    state.phase = PressPhase.Idle
                    state.lastEndedAtMs = now
                    return false
                }
                // Movement check
                val dx = fingerX - state.anchorX
                val dy = fingerY - state.anchorY
                val absDx = abs(dx)
                val absDy = abs(dy)
                val activation = dragActivationNorm
                if (max(absDx, absDy) >= activation &&
                    abs(absDx - absDy) >= DIRECTION_LOCK_MARGIN
                ) {
                    val axis = if (absDx > absDy) Axis.HORIZONTAL else Axis.VERTICAL
                    state.lockedAxis = axis
                    state.phase = PressPhase.Dragging
                    if (pendingEvent == null) {
                        pendingEvent = GestureEvent.DragStart(
                            kind = state.kind,
                            axis = axis,
                            startXNorm = state.anchorX,
                            startYNorm = state.anchorY,
                        )
                    }
                    return true
                }
                // LongPress only for primary, only while still in Pressing phase.
                val held = now - state.startedAtMs
                if (allowLongPress && held >= LONG_PRESS_THRESHOLD_MS) {
                    if (pendingEvent == null) {
                        pendingEvent = GestureEvent.LongPress(state.anchorX, state.anchorY)
                    }
                    state.phase = PressPhase.Consumed
                }
                true
            }
            PressPhase.Dragging -> {
                if (!isPinching) {
                    if (pendingEvent == null) {
                        pendingEvent = GestureEvent.DragEnd(
                            kind = state.kind,
                            axis = state.lockedAxis ?: Axis.VERTICAL,
                        )
                    }
                    state.phase = PressPhase.Idle
                    state.lastEndedAtMs = now
                    return false
                }
                val axis = state.lockedAxis ?: Axis.VERTICAL
                val total = when (axis) {
                    Axis.HORIZONTAL -> fingerX - state.anchorX
                    Axis.VERTICAL -> fingerY - state.anchorY
                }
                if (abs(total - state.lastDeltaSentNorm) >= DRAG_QUANTUM_NORM &&
                    pendingEvent == null
                ) {
                    val delta = total - state.lastDeltaSentNorm
                    state.lastDeltaSentNorm = total
                    pendingEvent = GestureEvent.DragDelta(
                        kind = state.kind,
                        axis = axis,
                        deltaNorm = delta,
                        totalNorm = total,
                    )
                }
                true
            }
            PressPhase.Consumed -> {
                if (!isPinching) {
                    state.phase = PressPhase.Idle
                    state.lastEndedAtMs = now
                    false
                } else {
                    true
                }
            }
        }
    }

    /**
     * When the hand leaves the frame, force-release any active drag so the
     * AccessibilityService can stop continuous loops. We can only emit one
     * event per frame, so DragEnd takes priority over Tap.
     */
    private fun forceReleaseAll(now: Long): GestureEvent? {
        var event: GestureEvent? = null
        for (state in arrayOf(primary, secondary)) {
            when (state.phase) {
                PressPhase.Dragging -> {
                    if (event == null) {
                        event = GestureEvent.DragEnd(
                            kind = state.kind,
                            axis = state.lockedAxis ?: Axis.VERTICAL,
                        )
                    }
                    state.phase = PressPhase.Idle
                    state.lastEndedAtMs = now
                }
                PressPhase.Pressing,
                PressPhase.Consumed -> {
                    // Press never confirmed → drop on the floor; no Tap fires
                    // when the hand abruptly disappears mid-pinch.
                    state.phase = PressPhase.Idle
                    state.lastEndedAtMs = now
                }
                PressPhase.Idle -> Unit
            }
        }
        return event
    }

    private fun buildCursor(
        primaryPressed: Boolean,
        secondaryPressed: Boolean,
        fingerX: Float,
        fingerY: Float,
        anchorX: Float,
        anchorY: Float,
        primaryRatio: Float,
        secondaryRatio: Float,
        now: Long,
    ): CursorState {
        val anyPressed = primaryPressed || secondaryPressed
        val handIsClosing = primaryRatio < PINCH_OPEN_RATIO || secondaryRatio < PINCH_OPEN_RATIO

        // Locked anchor while pressing or dragging.
        val activeKind = when {
            primary.phase != PressPhase.Idle -> primary
            secondary.phase != PressPhase.Idle -> secondary
            else -> null
        }

        return when (pointerMode) {
            PointerMode.ANCHORED -> {
                val visible = anyPressed || handIsClosing
                val (cx, cy) = if (activeKind != null) {
                    activeKind.anchorX to activeKind.anchorY
                } else if (handIsClosing) {
                    anchorX to anchorY
                } else {
                    fingerX to fingerY
                }
                CursorState(
                    xNorm = cx,
                    yNorm = cy,
                    isPressed = anyPressed,
                    isVisible = visible,
                )
            }
            PointerMode.FREE -> {
                val (rawX, rawY) = if (activeKind != null) {
                    activeKind.anchorX to activeKind.anchorY
                } else {
                    xFilter.filter(fingerX, now) to yFilter.filter(fingerY, now)
                }
                CursorState(
                    xNorm = rawX,
                    yNorm = rawY,
                    isPressed = anyPressed,
                    isVisible = true,
                )
            }
        }
    }

    private fun resetFreeFilters() {
        xFilter.reset()
        yFilter.reset()
    }

    /** Stayed within a small box for STABILITY_WINDOW_MS — rejects pinches mid-motion. */
    private fun isCursorStable(now: Long): Boolean {
=======
    private fun isCursorStable(now: Long, threshold: Float): Boolean {
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
        var count = 0
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (sample in tipBuffer) {
            if (now - sample.timeMs > STABILITY_WINDOW_MS) continue
            count++
            if (sample.x < minX) minX = sample.x
            if (sample.x > maxX) maxX = sample.x
            if (sample.y < minY) minY = sample.y
            if (sample.y > maxY) maxY = sample.y
        }
        if (count < MIN_STABILITY_SAMPLES) return false
        return (maxX - minX) < threshold &&
            (maxY - minY) < threshold
    }

    /** Index finger isn't fully curled (rejects fist-like poses with low pinch ratio). */
    private fun isIndexNotCurled(
        lm: List<NormalizedLandmark>,
        wrist: NormalizedLandmark,
    ): Boolean = distance(lm[8], wrist) > distance(lm[5], wrist) * INDEX_GATE_RATIO

    private fun extended(
        lm: List<NormalizedLandmark>,
        wrist: NormalizedLandmark,
        tip: Int,
        mcp: Int,
    ): Boolean = distance(lm[tip], wrist) > distance(lm[mcp], wrist) * EXTEND_RATIO

    private fun curled(
        lm: List<NormalizedLandmark>,
        wrist: NormalizedLandmark,
        tip: Int,
        mcp: Int,
    ): Boolean = distance(lm[tip], wrist) < distance(lm[mcp], wrist) * CURL_RATIO

    /**
     * Pinky-only Back gesture 🤙: only the pinky is extended, hand is held in
     * that pose for [BACK_HOLD_MS] before Back fires. A cooldown of
     * [BACK_COOLDOWN_MS] follows so a single held pose doesn't repeat.
     */
    private fun updateBack(lm: List<NormalizedLandmark>, now: Long) {
        if (!isPinkyOnlyPose(lm)) {
            backHeldSinceMs = null
            return
        }
        val started = backHeldSinceMs
        if (started == null) {
            backHeldSinceMs = now
            return
        }
        if (now - started >= BACK_HOLD_MS && now - lastBackAtMs > BACK_COOLDOWN_MS) {
            if (pendingEvent == null) pendingEvent = GestureEvent.Back
            lastBackAtMs = now
            backHeldSinceMs = null
        }
    }

    /** Pinky-only 🤙: only pinky extended, index + middle + ring curled. */
    private fun isPinkyOnlyPose(lm: List<NormalizedLandmark>): Boolean {
        val w = lm[0]
        return curled(lm, w, 8, 5) &&
            curled(lm, w, 12, 9) &&
            curled(lm, w, 16, 13) &&
            extended(lm, w, 20, 17)
    }

    /** Pointing ☝️: only index extended, others curled. Drives Flick UP. */
    private fun isPointingPose(lm: List<NormalizedLandmark>): Boolean {
        val w = lm[0]
        return extended(lm, w, 8, 5) &&
            curled(lm, w, 12, 9) &&
            curled(lm, w, 16, 13) &&
            curled(lm, w, 20, 17)
    }

    /** Victory ✌️: index + middle extended, ring + pinky curled. Drives Flick DOWN. */
    private fun isVictoryPose(lm: List<NormalizedLandmark>): Boolean {
        val w = lm[0]
        return extended(lm, w, 8, 5) &&
            extended(lm, w, 12, 9) &&
            curled(lm, w, 16, 13) &&
            curled(lm, w, 20, 17)
    }

    private fun distance(a: NormalizedLandmark, b: NormalizedLandmark): Float {
        val dx = a.x() - b.x()
        val dy = a.y() - b.y()
        return sqrt(dx * dx + dy * dy)
    }

    private fun max(a: Float, b: Float): Float = if (a > b) a else b

    // ---- Types ----

    enum class PointerMode { ANCHORED, FREE }

    private enum class PressPhase { Idle, Pressing, Dragging, Consumed }

    private enum class FlickState { Idle, Armed, Cooldown }

    private data class FlickSample(val timeMs: Long, val x: Float, val y: Float)

    private class KindState(val kind: PinchKind) {
        var phase: PressPhase = PressPhase.Idle
        var startedAtMs: Long = 0L
        var lastEndedAtMs: Long = 0L
        var anchorX: Float = 0f
        var anchorY: Float = 0f
        var lockedAxis: Axis? = null
        var lastDeltaSentNorm: Float = 0f
    }

    private data class TipSample(
        val timeMs: Long,
        val x: Float,
        val y: Float,
        val pinchRatio: Float,
    )

    data class Result(
        val cursor: CursorState?,
        val handVisible: Boolean,
        val event: GestureEvent?,
    )

    /**
     * One-Euro filter — adaptive low-pass that responds quickly to fast motion
     * but smooths heavily when the input is near-stationary. Used only in
     * Free pointer mode to suppress MediaPipe's ±0.5–1% normalized jitter.
     *
     * Defaults at 12 fps: minCutoff=1.0, beta=0.007, dCutoff=1.0.
     */
    private class OneEuroFilter(
        var minCutoff: Float = 1.0f,
        var beta: Float = 0.007f,
        var dCutoff: Float = 1.0f,
    ) {
        private var xPrev = 0f
        private var dxPrev = 0f
        private var tPrev = 0L
        private var inited = false

        fun reset() {
            inited = false
        }

        fun filter(x: Float, tMs: Long): Float {
            if (!inited) {
                xPrev = x
                dxPrev = 0f
                tPrev = tMs
                inited = true
                return x
            }
            val dt = ((tMs - tPrev).coerceAtLeast(1L)) / 1000f
            val dx = (x - xPrev) / dt
            val edx = lowpass(dx, dxPrev, alpha(dt, dCutoff))
            val cutoff = minCutoff + beta * abs(edx)
            val ex = lowpass(x, xPrev, alpha(dt, cutoff))
            xPrev = ex
            dxPrev = edx
            tPrev = tMs
            return ex
        }

        private fun alpha(dt: Float, cutoff: Float): Float {
            val tau = 1f / (2f * PI.toFloat() * cutoff)
            return 1f / (1f + tau / dt)
        }

        private fun lowpass(x: Float, xPrev: Float, a: Float): Float =
            a * x + (1f - a) * xPrev
    }

    companion object {
        // Pinch is "confirmed" below this ratio.
        private const val PINCH_RATIO_THRESHOLD = 0.28f

        // A kind only fires if its pinch ratio beats the other kind by this margin.
        // Mitigates index/middle confusion when the unused finger is partially curled.
        private const val PINCH_MARGIN = 0.06f

        // Hand is "clearly open" above this ratio; used to anchor the cursor.
        private const val PINCH_OPEN_RATIO = 0.50f
        private const val TIP_BUFFER_MS = 500L

        // Stability gate: cursor must stay within this normalized box for this long.
        private const val STABILITY_WINDOW_MS = 250L
        private const val STABILITY_THRESHOLD = 0.04f
        private const val MIN_STABILITY_SAMPLES = 3

        // Index-finger pose gate: tip must be ≥ INDEX_GATE_RATIO × MCP distance from wrist.
        private const val INDEX_GATE_RATIO = 1.1f

        // Pinch must be held this long before a Tap registers (kills MediaPipe jitter).
        private const val MIN_TAP_HOLD_MS = 80L
        private const val LONG_PRESS_THRESHOLD_MS = 600L
        private const val REARM_COOLDOWN_MS = 400L

        // Drag activation: |dx| or |dy| must cross this; dominant axis must beat the other
        // by DIRECTION_LOCK_MARGIN before the axis locks.
        const val DEFAULT_DRAG_ACTIVATION_NORM = 0.06f
        private const val DIRECTION_LOCK_MARGIN = 0.015f

        // Emit a DragDelta every this much accumulated movement on the locked axis.
        private const val DRAG_QUANTUM_NORM = 0.01f

        // After the hand has been gone for this long, the One-Euro filter is
        // reset so the cursor doesn't teleport when the hand reappears.
        private const val FREE_FILTER_RESET_MS = 500L

        // Pose-detection ratios (re-introduced for Flick gestures).
        private const val EXTEND_RATIO = 1.4f
        private const val CURL_RATIO = 1.2f

        // Flick gesture: sliding window of fingertip samples, displacement +
        // peak-velocity gates, mostly-vertical guard, and post-fire cooldown.
        private const val FLICK_WINDOW_MS = 250L
        private const val FLICK_MIN_DISPLACEMENT_NORM = 0.12f
        private const val FLICK_MIN_VELOCITY_NORM_PER_S = 0.7f
        private const val FLICK_COOLDOWN_MS = 600L
        private const val FLICK_DIRECTION_RATIO = 1.5f

        // Back: pinky-only pose 🤙 must be held this long before firing, with a
        // cooldown afterwards so a single held pose doesn't repeat.
        private const val BACK_HOLD_MS = 800L
        private const val BACK_COOLDOWN_MS = 1500L
    }
}
