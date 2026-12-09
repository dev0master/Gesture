package com.imaa.gestures.gesture

/**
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

    /** Begin continuous scroll in the given direction. */
    data class ScrollStart(val direction: Direction) : GestureEvent()

    /** Stop any ongoing continuous scroll. */
    data object ScrollStop : GestureEvent()

    /** System back action. */
    data object Back : GestureEvent()

    enum class Direction { UP, DOWN }
}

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
