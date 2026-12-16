package com.imaa.gestures.gesture

/**
<<<<<<< HEAD
 * Spatial-Touch-style event vocabulary.
 *
 * Two pinch kinds (PRIMARY = thumb+index, SECONDARY = thumb+middle) each emit
 * the same drag lifecycle: Start → Delta(*) → End. Quick releases without
 * crossing the drag threshold collapse to Tap / SecondaryTap.
 *
 * Mapping to system actions (Volume, Seek, Scroll, Swipe) lives in the
 * AccessibilityService, not in the detector.
 */
sealed class GestureEvent {

    /** Primary quick pinch (thumb+index) at normalized image coordinates (0..1). */
    data class Tap(val xNorm: Float, val yNorm: Float) : GestureEvent()

    /** Primary pinch held > LONG_PRESS_THRESHOLD_MS without crossing drag threshold. */
    data class LongPress(val xNorm: Float, val yNorm: Float) : GestureEvent()
=======
 * Discrete gestures.
 *
 * Tap / LongPress positions: [GestureDetector] fills them with normalized
 * image coordinates; [com.imaa.gestures.service.GestureForegroundService]
 * replaces them with the cursor's screen position in pixels (from
 * [PointerController]) before publishing on [GestureBus]. Consumers of the
 * bus therefore always receive screen pixels.
 */
sealed class GestureEvent {
    /** Single tap at the given position. */
    data class Tap(val x: Float, val y: Float) : GestureEvent()

    /** Long press at the given position. */
    data class LongPress(val x: Float, val y: Float) : GestureEvent()
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6

    /** Secondary quick pinch (thumb+middle). Currently unmapped. */
    data object SecondaryTap : GestureEvent()

    /** Pinky-only pose 🤙 held for BACK_HOLD_MS. Mapped to GLOBAL_ACTION_BACK. */
    data object Back : GestureEvent()

    /** Drag began: pinch was held, movement crossed activation threshold, axis locked. */
    data class DragStart(
        val kind: PinchKind,
        val axis: Axis,
        val startXNorm: Float,
        val startYNorm: Float,
    ) : GestureEvent()

    /**
     * Continuous drag update along the locked axis.
     *
     * @param deltaNorm signed delta since the previous emit, in normalized image
     *                  coordinates (positive = right or down in image space)
     * @param totalNorm signed total displacement since DragStart, same convention
     */
    data class DragDelta(
        val kind: PinchKind,
        val axis: Axis,
        val deltaNorm: Float,
        val totalNorm: Float,
    ) : GestureEvent()

    /** Drag ended (pinch released or hand left frame). */
    data class DragEnd(
        val kind: PinchKind,
        val axis: Axis,
    ) : GestureEvent()

    /**
     * Mid-air flick — discrete page-scroll gesture.
     *   UP   = index pose ☝️, finger flicks rapidly upward → scroll content up.
     *   DOWN = victory pose ✌️, fingers flick rapidly downward → scroll content down.
     */
    data class Flick(val direction: FlickDirection) : GestureEvent()
}

enum class PinchKind { PRIMARY, SECONDARY }

enum class Axis { HORIZONTAL, VERTICAL }

enum class FlickDirection { UP, DOWN }

/**
<<<<<<< HEAD
 * Continuous cursor state pushed every frame the hand is visible. Coordinates
 * are normalized to [0, 1] in the rotated image frame; consumers (overlay,
 * accessibility service) handle the front-camera X mirroring themselves.
 *
 * [isVisible] is true when the cursor should be drawn. In Anchored mode this
 * is only true while a press/drag is in progress; in Free mode it's true
 * whenever the hand is in frame.
=======
 * Cursor state pushed every frame the hand is visible.
 *
 * As returned by [GestureDetector], [x]/[y] are normalized image coordinates;
 * on [GestureBus] they are screen pixels computed by [PointerController].
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
 */
data class CursorState(
    val x: Float,
    val y: Float,
    val isPressed: Boolean,
    val isVisible: Boolean = true,
)
