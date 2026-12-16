package com.imaa.gestures.gesture

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process bus connecting the foreground service (producer) to the
 * accessibility service and on-screen overlays (consumers).
 *
 *  - [events]      discrete gestures (Tap, LongPress, SecondaryTap, Drag*) → system actions
 *  - [cursor]      latest cursor position + pressed/visible flags          → CursorOverlay
 *  - [handVisible] whether a hand is currently in frame                    → overlay fade gate
 *  - [drag]        latest drag-HUD snapshot (axis + magnitude) or null     → optional DragOverlay
 */
object GestureBus {

    private val _events = MutableSharedFlow<GestureEvent>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = _events.asSharedFlow()

    private val _cursor = MutableStateFlow<CursorState?>(null)
    val cursor: StateFlow<CursorState?> = _cursor.asStateFlow()

    private val _handVisible = MutableStateFlow(false)
    val handVisible: StateFlow<Boolean> = _handVisible.asStateFlow()

    private val _drag = MutableStateFlow<DragHud?>(null)
    val drag: StateFlow<DragHud?> = _drag.asStateFlow()

    private val _landmarks = MutableStateFlow<List<NormalizedLandmark>?>(null)
    val landmarks: StateFlow<List<NormalizedLandmark>?> = _landmarks.asStateFlow()

    fun emit(event: GestureEvent) {
        _events.tryEmit(event)
    }

    fun setCursor(state: CursorState?) {
        _cursor.value = state
    }

    fun setHandVisible(visible: Boolean) {
        _handVisible.value = visible
    }

    fun setDrag(hud: DragHud?) {
        _drag.value = hud
    }

    fun setLandmarks(landmarks: List<NormalizedLandmark>?) {
        _landmarks.value = landmarks
    }

    /** Lightweight HUD snapshot consumed by the optional drag-direction overlay. */
    data class DragHud(
        val kind: PinchKind,
        val axis: Axis,
        val totalNorm: Float,
    )
}
