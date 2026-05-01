package com.imaa.gestures.gesture

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process bus carrying three streams from the foreground service to the
 * accessibility service and the on-screen overlays:
 *
 *  - [events]: discrete gestures (Tap, LongPress, ScrollStart/Stop, Back) — drives system actions.
 *  - [cursor]: latest cursor position + pressed state — drives the cursor dot overlay.
 *  - [rocker]: latest rocker state — drives the rocker (3-circle) overlay.
 */
object GestureBus {

    private val _events = MutableSharedFlow<GestureEvent>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = _events.asSharedFlow()

    private val _cursor = MutableStateFlow<CursorState?>(null)
    val cursor: StateFlow<CursorState?> = _cursor.asStateFlow()

    private val _rocker = MutableStateFlow(GestureDetector.RockerState.Inactive)
    val rocker: StateFlow<GestureDetector.RockerState> = _rocker.asStateFlow()

    fun emit(event: GestureEvent) {
        _events.tryEmit(event)
    }

    fun setCursor(state: CursorState?) {
        _cursor.value = state
    }

    fun setRocker(state: GestureDetector.RockerState) {
        _rocker.value = state
    }
}
