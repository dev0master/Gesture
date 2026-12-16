package com.imaa.gestures.gesture

/**
 * Spatial-Touch-style event vocabulary.
 *
 * Two pinch kinds (PRIMARY = thumb+index, SECONDARY = thumb+middle) each emit
 * the same drag lifecycle: Start → Delta(*) → End. Quick releases without
 * crossing the drag threshold collapse to Tap / SecondaryTap.
 *
 * Mapping to system actions (Volume, Seek, Scroll, Swipe) lives in the
 * AccessibilityService, not in the detector.
 *
 * Tap / LongPress positions: [GestureDetector] fills them with normalized
 * image coordinates; [com.imaa.gestures.service.GestureForegroundService]
 * replaces them with the cursor's screen position in pixels (from
 * [PointerController]) before publishing on [GestureBus]. Consumers of the
 * bus therefore always receive screen pixels.
 */
sealed class GestureEvent {

    /** Primary quick pinch (thumb+index) at the given position. */
    data class Tap(val x: Float, val y: Float) : GestureEvent()

    /** Primary pinch held > LONG_PRESS_THRESHOLD_MS without crossing drag threshold. */
    data class LongPress(val x: Float, val y: Float) : GestureEvent()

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
 * Cursor state pushed every frame the hand is visible.
 *
 * As returned by [GestureDetector], [x]/[y] are normalized image coordinates;
 * on [GestureBus] they are screen pixels computed by [PointerController].
 */
data class CursorState(
    val x: Float,
    val y: Float,
    val isPressed: Boolean,
)
