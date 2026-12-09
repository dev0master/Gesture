package com.imaa.gestures.gesture

import android.os.SystemClock
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.sqrt

/**
 * Stateful gesture recognizer.
 *
 * Each call to [process] returns a [Result] with:
 *   - [Result.cursor]: the visible cursor position + pressed flag for this
 *     frame, or null when no hand is in view.
 *   - [Result.event]: a discrete [GestureEvent] when a transition fired,
 *     otherwise null.
 *
 * Cursor anchoring (the reason this class is non-trivial):
 *   When the user begins to pinch, the index fingertip curls toward the
 *   thumb — typically a 100–200 ms motion that drags the raw landmark
 *   noticeably away from where the user was aiming. To keep the click
 *   target on the spot the user actually wants, we keep a short rolling
 *   buffer of recent fingertip samples and "rewind" to the most recent
 *   sample where the hand was clearly open (pinch ratio > [PINCH_OPEN_RATIO]).
 *   That anchored position is used both for the visible dot AND for the
 *   eventual Tap / LongPress.
 *
 * Pinch state machine:
 *   Idle ──pinch close──► Pressing
 *   Pressing ──release before LONG_PRESS_MS──► (emit Tap) Idle
 *   Pressing ──held ≥ LONG_PRESS_MS──► (emit LongPress) Consumed
 *   Consumed ──release──► Idle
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

    // Press state
    private var pressState: PressPhase = PressPhase.Idle
    private var pressStartedAtMs: Long = 0L
    private var pressedX: Float = 0f
    private var pressedY: Float = 0f
    private var lastPressEndedAtMs: Long = 0L

    // Cursor anchor: rolling buffer of recent fingertip samples
    private val tipBuffer = ArrayDeque<TipSample>()

    // Rocker state (continuous scroll via three-pose state machine)
    private var rockerState: RockerState = RockerState.Inactive
    private var rockerLastPoseSeenMs: Long = 0L
    private var rockerCandidateState: RockerState? = null
    private var rockerCandidateSinceMs: Long = 0L

    val currentRockerState: RockerState get() = rockerState

    // Back state
    private var backPoseHeldSinceMs: Long? = null
    private var lastBackAtMs: Long = 0L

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

        val wrist = landmarks[0]
        val middleMcp = landmarks[9]
        val handSize = distance(wrist, middleMcp).coerceAtLeast(0.001f)

        val indexTip = landmarks[8]
        val thumbTip = landmarks[4]
        val fingerX = landmarks[pointerLandmark].x()
        val fingerY = landmarks[pointerLandmark].y()
        val stabilityThreshold = stabilityRelative?.let { it * handSize } ?: STABILITY_THRESHOLD

        val pinchRatio = distance(thumbTip, indexTip) / handSize
        val isPinching = pinchRatio < PINCH_RATIO_THRESHOLD
        val handIsClosing = pinchRatio < PINCH_OPEN_RATIO

        // Push current sample, age out anything older than the rewind window.
        tipBuffer.addLast(TipSample(now, fingerX, fingerY, pinchRatio))
        while (tipBuffer.isNotEmpty() && now - tipBuffer.first().timeMs > TIP_BUFFER_MS) {
            tipBuffer.removeFirst()
        }

        // Most recent sample where the hand was clearly open. This is "where
        // the user was aiming just before they started closing their fingers."
        val lastOpenSample = tipBuffer.lastOrNull { it.pinchRatio > PINCH_OPEN_RATIO }
        val anchorX = lastOpenSample?.x ?: fingerX
        val anchorY = lastOpenSample?.y ?: fingerY

        var event: GestureEvent? = null
        var cursorIsPressed = false
        var cursorX = fingerX
        var cursorY = fingerY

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

        // Scroll & Back are only considered when the press machine is idle —
        // otherwise a closing hand could trigger conflicting events.
        val pressIdle = pressState == PressPhase.Idle && !cursorIsPressed

        // ---------- Rocker (continuous scroll via three-pose state machine) ----------
        if (event == null && pressIdle) {
            event = updateRocker(landmarks, now)
        }
        val rockerActive = rockerState != RockerState.Inactive

        // ---------- Pinky-only held → Back ----------
        // Pinky-only is incompatible with every rocker pose, so it can fire freely.
        if (event == null && pressIdle) {
            if (isPinkyOnlyPose(landmarks)) {
                val started = backPoseHeldSinceMs
                if (started == null) {
                    backPoseHeldSinceMs = now
                } else if (now - started >= BACK_HOLD_MS && now - lastBackAtMs > BACK_COOLDOWN_MS) {
                    backPoseHeldSinceMs = null
                    lastBackAtMs = now
                    event = GestureEvent.Back
                }
            } else {
                backPoseHeldSinceMs = null
            }
        } else {
            backPoseHeldSinceMs = null
        }

        return Result(
            cursor = CursorState(cursorX, cursorY, cursorIsPressed),
            event = event,
        )
    }

    private fun isOpenPalm(lm: List<NormalizedLandmark>): Boolean {
        val wrist = lm[0]
        return extended(lm, wrist, tip = 8, mcp = 5) &&
            extended(lm, wrist, tip = 12, mcp = 9) &&
            extended(lm, wrist, tip = 16, mcp = 13) &&
            extended(lm, wrist, tip = 20, mcp = 17)
    }

    /**
     * True when the fingertip has stayed within a small box for the last
     * STABILITY_WINDOW_MS. Used to reject pinches made while the hand is
     * actively moving (those are almost always accidental).
     */
    private fun isCursorStable(now: Long, threshold: Float): Boolean {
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

    /**
     * True when the index finger is at least loosely extended (tip is well
     * past the MCP joint relative to the wrist). Rejects fist-like poses
     * where thumb and index are coincidentally close together.
     */
    private fun isIndexNotCurled(
        lm: List<NormalizedLandmark>,
        wrist: NormalizedLandmark,
    ): Boolean = distance(lm[8], wrist) > distance(lm[5], wrist) * INDEX_GATE_RATIO

    private fun isClosedFist(lm: List<NormalizedLandmark>): Boolean {
        val wrist = lm[0]
        return curled(lm, wrist, tip = 8, mcp = 5) &&
            curled(lm, wrist, tip = 12, mcp = 9) &&
            curled(lm, wrist, tip = 16, mcp = 13) &&
            curled(lm, wrist, tip = 20, mcp = 17)
    }

    /** Victory / peace ✌️: index + middle extended, ring + pinky curled. Neutral rocker pose. */
    private fun isVictoryPose(lm: List<NormalizedLandmark>): Boolean {
        val wrist = lm[0]
        return extended(lm, wrist, tip = 8, mcp = 5) &&
            extended(lm, wrist, tip = 12, mcp = 9) &&
            curled(lm, wrist, tip = 16, mcp = 13) &&
            curled(lm, wrist, tip = 20, mcp = 17)
    }

    /** Pointing ☝️: only index extended, middle + ring + pinky curled. ScrollUp pose. */
    private fun isPointingPose(lm: List<NormalizedLandmark>): Boolean {
        val wrist = lm[0]
        return extended(lm, wrist, tip = 8, mcp = 5) &&
            curled(lm, wrist, tip = 12, mcp = 9) &&
            curled(lm, wrist, tip = 16, mcp = 13) &&
            curled(lm, wrist, tip = 20, mcp = 17)
    }

    /** Pinky-only 🤙: only pinky extended, index + middle + ring curled. Back gesture. */
    private fun isPinkyOnlyPose(lm: List<NormalizedLandmark>): Boolean {
        val wrist = lm[0]
        return curled(lm, wrist, tip = 8, mcp = 5) &&
            curled(lm, wrist, tip = 12, mcp = 9) &&
            curled(lm, wrist, tip = 16, mcp = 13) &&
            extended(lm, wrist, tip = 20, mcp = 17)
    }

    private fun updateRocker(lm: List<NormalizedLandmark>, now: Long): GestureEvent? {
        // Activation is gated by isVictoryPose only — user must show "✌️" before any
        // scroll fires. This preserves Back behaviour for users who close their fist
        // without first entering rocker mode.
        val target: RockerState? = when {
            rockerState == RockerState.Inactive && isVictoryPose(lm) -> RockerState.Neutral
            rockerState != RockerState.Inactive && isVictoryPose(lm) -> RockerState.Neutral
            rockerState != RockerState.Inactive && isPointingPose(lm) -> RockerState.ScrollUp
            rockerState != RockerState.Inactive && isClosedFist(lm) -> RockerState.ScrollDown
            else -> null
        }
        if (target != null) rockerLastPoseSeenMs = now

        if (target != rockerCandidateState) {
            rockerCandidateState = target
            rockerCandidateSinceMs = now
        }

        val previous = rockerState
        val readyToCommit = target != null &&
            target != rockerState &&
            now - rockerCandidateSinceMs >= ROCKER_DEBOUNCE_MS

        if (readyToCommit) {
            rockerState = target!!
        } else if (target == null &&
            rockerState != RockerState.Inactive &&
            now - rockerLastPoseSeenMs > ROCKER_TIMEOUT_MS
        ) {
            rockerState = RockerState.Inactive
        }

        return when {
            previous == rockerState -> null
            rockerState == RockerState.ScrollUp ->
                GestureEvent.ScrollStart(GestureEvent.Direction.UP)
            rockerState == RockerState.ScrollDown ->
                GestureEvent.ScrollStart(GestureEvent.Direction.DOWN)
            previous == RockerState.ScrollUp || previous == RockerState.ScrollDown ->
                GestureEvent.ScrollStop
            else -> null
        }
    }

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

    private fun distance(a: NormalizedLandmark, b: NormalizedLandmark): Float {
        val dx = a.x() - b.x()
        val dy = a.y() - b.y()
        return sqrt(dx * dx + dy * dy)
    }

    private fun resetTransientState() {
        backPoseHeldSinceMs = null
        tipBuffer.clear()
        rockerCandidateState = null
        // pressState and rockerState intentionally NOT reset — losing the hand mid-pinch
        // shouldn't fire a phantom Tap on the next frame, and the rocker timeout in
        // process() handles dropping rocker mode.
    }

    enum class RockerState { Inactive, Neutral, ScrollUp, ScrollDown }

    private data class TipSample(
        val timeMs: Long,
        val x: Float,
        val y: Float,
        val pinchRatio: Float,
    )

    private enum class PressPhase { Idle, Pressing, Consumed }

    data class Result(val cursor: CursorState?, val event: GestureEvent?)

    companion object {
        // Pinch is "confirmed" below this ratio; press state machine fires.
        // Tightened from 0.35 to 0.28 — fingers must really meet, not just
        // come close, which kills incidental "near-pinches" during normal
        // hand movement.
        private const val PINCH_RATIO_THRESHOLD = 0.28f
        // Hand is "clearly open" above this ratio; used to anchor the cursor.
        private const val PINCH_OPEN_RATIO = 0.50f
        // How far back to look for a pre-pinch open-hand position.
        private const val TIP_BUFFER_MS = 500L

        // The cursor must have stayed within STABILITY_THRESHOLD of normalized
        // image space for STABILITY_WINDOW_MS before a pinch will register.
        // Filters out pinches made while moving.
        private const val STABILITY_WINDOW_MS = 250L
        private const val STABILITY_THRESHOLD = 0.04f
        private const val MIN_STABILITY_SAMPLES = 3

        // Index-finger pose gate: tip must be at least 1.1× the MCP-to-wrist
        // distance from the wrist. Rejects fist / claw poses that happen to
        // have low pinch ratio.
        private const val INDEX_GATE_RATIO = 1.1f

        // Pinch must be held this long before a Tap is registered. Filters
        // out single-frame noise pinches from MediaPipe jitter.
        private const val MIN_TAP_HOLD_MS = 80L

        private const val LONG_PRESS_THRESHOLD_MS = 600L
        private const val REARM_COOLDOWN_MS = 400L

        private const val EXTEND_RATIO = 1.4f
        private const val CURL_RATIO = 1.2f

        // Rocker timings.
        private const val ROCKER_DEBOUNCE_MS = 120L
        private const val ROCKER_TIMEOUT_MS = 800L

        private const val BACK_HOLD_MS = 1000L
        private const val BACK_COOLDOWN_MS = 1500L
    }
}
