package com.imaa.gestures.gesture

sealed class GestureEvent {
    /** Single tap at the given normalized image coordinates (0..1). */
    data class Tap(val xNorm: Float, val yNorm: Float) : GestureEvent()

    /** Long press at the given normalized image coordinates (0..1). */
    data class LongPress(val xNorm: Float, val yNorm: Float) : GestureEvent()

    /** Begin continuous scroll in the given direction. */
    data class ScrollStart(val direction: Direction) : GestureEvent()

    /** Stop any ongoing continuous scroll. */
    data object ScrollStop : GestureEvent()

    /** System back action. */
    data object Back : GestureEvent()

    enum class Direction { UP, DOWN }
}

/**
 * Continuous cursor state pushed every frame the hand is visible. Coordinates
 * are normalized to [0, 1] in the rotated image frame; consumers (overlay,
 * accessibility service) handle the front-camera X mirroring themselves.
 */
data class CursorState(
    val xNorm: Float,
    val yNorm: Float,
    val isPressed: Boolean,
)
