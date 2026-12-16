package com.imaa.gestures.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
<<<<<<< HEAD
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
=======
import android.util.Log
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
import android.view.accessibility.AccessibilityEvent
import com.imaa.gestures.gesture.Axis
import com.imaa.gestures.gesture.ContinuousAction
import com.imaa.gestures.gesture.FlickDirection
import com.imaa.gestures.gesture.GestureAction
import com.imaa.gestures.gesture.GestureBus
import com.imaa.gestures.gesture.GestureEvent
<<<<<<< HEAD
import com.imaa.gestures.gesture.PinchKind
import com.imaa.gestures.gesture.Settings
=======
import com.imaa.gestures.ui.ScreenSize
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Subscribes to [GestureBus.events] and turns each gesture into a system action.
 *
 * Action mapping is now user-configurable via [Settings]:
 *   - 6 discrete gestures (Tap, LongPress, SecondaryTap, Back, Flick UP/DOWN)
 *     each pick from [GestureAction] (~20 actions: Back/Home/Recents/Notifications/
 *     Quick Settings/Lock/Screenshot/Play-Pause/Next/Prev/Volume±/Swipe directions/
 *     Tap/LongPress/None).
 *   - 3 continuous drag gestures pick from [ContinuousAction] (Volume/Seek/Scroll/
 *     Swipe-Horizontal/None). The drag's locked axis carries the direction sign.
 *
<<<<<<< HEAD
 * Front-camera coordinates are mirrored on X (the user's right hand appears on
 * the left of the camera image). Mirroring is centralised in [dispatchPointStroke].
=======
 * Tap / LongPress positions arrive in screen pixels (the foreground service's
 * PointerController already mirrors the camera image and maps to the screen).
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
 */
class GestureAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectionJob: Job? = null
    private var continuousScrollJob: Job? = null
    private var continuousSwipeJob: Job? = null

    private val dragAccum = mutableMapOf<DragKey, Float>()
    private var lastSeekAtMs: Long = 0L

    private val audio: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "accessibility service connected")
        Settings.init(applicationContext)
        collectionJob?.cancel()
        collectionJob = scope.launch {
            GestureBus.events.collect { event -> handle(event) }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        collectionJob?.cancel()
        collectionJob = null
        stopAllContinuous()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopAllContinuous()
        scope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun handle(event: GestureEvent) {
        Log.i(TAG, "executing $event")
        when (event) {
<<<<<<< HEAD
            is GestureEvent.Tap ->
                executeDiscrete(Settings.tapAction.value, event.xNorm, event.yNorm)
            is GestureEvent.LongPress ->
                executeDiscrete(Settings.longPressAction.value, event.xNorm, event.yNorm)
            GestureEvent.SecondaryTap -> {
                val (x, y) = currentCursor()
                executeDiscrete(Settings.secondaryTapAction.value, x, y)
            }
            GestureEvent.Back -> {
                val (x, y) = currentCursor()
                executeDiscrete(Settings.backAction.value, x, y)
            }
            is GestureEvent.Flick -> {
                val action = when (event.direction) {
                    FlickDirection.UP -> Settings.flickUpAction.value
                    FlickDirection.DOWN -> Settings.flickDownAction.value
                }
                val (x, y) = currentCursor()
                executeDiscrete(action, x, y)
            }
            is GestureEvent.DragStart -> onDragStart(event)
            is GestureEvent.DragDelta -> onDragDelta(event)
            is GestureEvent.DragEnd -> onDragEnd(event)
        }
    }

    /** Resolve a meaningful x/y for a discrete event that doesn't carry coords. */
    private fun currentCursor(): Pair<Float, Float> {
        val c = GestureBus.cursor.value
        return (c?.xNorm ?: 0.5f) to (c?.yNorm ?: 0.5f)
    }

    // ---- Discrete action dispatcher ----

    private fun executeDiscrete(action: GestureAction, xNorm: Float, yNorm: Float) {
        when (action) {
            GestureAction.NONE -> Unit
            GestureAction.TAP -> dispatchPointStroke(xNorm, yNorm, TAP_DURATION_MS)
            GestureAction.LONG_PRESS -> dispatchPointStroke(xNorm, yNorm, LONG_PRESS_DURATION_MS)
            GestureAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            GestureAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            GestureAction.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            GestureAction.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            GestureAction.QUICK_SETTINGS -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            GestureAction.POWER_DIALOG -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            GestureAction.LOCK_SCREEN -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    Log.w(TAG, "lock-screen action requires Android 9+")
                }
            }
            GestureAction.SCREENSHOT -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                } else {
                    Log.w(TAG, "screenshot action requires Android 9+")
                }
            }
            GestureAction.PLAY_PAUSE -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            GestureAction.NEXT_TRACK -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            GestureAction.PREV_TRACK -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            GestureAction.VOLUME_UP -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI,
            )
            GestureAction.VOLUME_DOWN -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI,
            )
            GestureAction.SWIPE_UP -> dispatchVerticalSwipe(direction = VerticalSwipe.UP)
            GestureAction.SWIPE_DOWN -> dispatchVerticalSwipe(direction = VerticalSwipe.DOWN)
            GestureAction.SWIPE_LEFT -> dispatchHorizontalSwipe(direction = SwipeDirection.LEFT)
            GestureAction.SWIPE_RIGHT -> dispatchHorizontalSwipe(direction = SwipeDirection.RIGHT)
        }
    }

    // ---- Single-stroke gesture primitives ----

    private fun dispatchPointStroke(xNorm: Float, yNorm: Float, durationMs: Long) {
=======
            is GestureEvent.Tap -> dispatchPointStroke(event.x, event.y, TAP_DURATION_MS)
            is GestureEvent.LongPress -> dispatchPointStroke(event.x, event.y, LONG_PRESS_DURATION_MS)
            is GestureEvent.ScrollStart -> startContinuousScroll(event.direction)
            GestureEvent.ScrollStop -> stopContinuousScroll()
            GestureEvent.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun dispatchPointStroke(rawX: Float, rawY: Float, durationMs: Long) {
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
        val (w, h) = screenSize()
        val x = rawX.coerceIn(0f, w - 1f)
        val y = rawY.coerceIn(0f, h - 1f)

        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchVerticalSwipe(direction: VerticalSwipe) {
        val (w, h) = screenSize()
        val cx = w / 2f
        val (yStart, yEnd) = when (direction) {
            VerticalSwipe.UP -> 0.75f * h to 0.25f * h
            VerticalSwipe.DOWN -> 0.25f * h to 0.75f * h
        }
        val path = Path().apply {
            moveTo(cx, yStart)
            lineTo(cx, yEnd)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, FLICK_STROKE_DURATION_MS)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchHorizontalSwipe(direction: SwipeDirection) {
        val (w, h) = screenSize()
        val cy = h * 0.55f
        val (xStart, xEnd) = when (direction) {
            SwipeDirection.LEFT -> 0.75f * w to 0.25f * w
            SwipeDirection.RIGHT -> 0.25f * w to 0.75f * w
        }
        val path = Path().apply {
            moveTo(xStart, cy)
            lineTo(xEnd, cy)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, FLICK_STROKE_DURATION_MS)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    // ---- Drag lifecycle (continuous behaviours from Settings) ----

    private fun continuousActionFor(kind: PinchKind, axis: Axis): ContinuousAction = when {
        kind == PinchKind.PRIMARY && axis == Axis.VERTICAL -> Settings.pinchVerticalAction.value
        kind == PinchKind.PRIMARY && axis == Axis.HORIZONTAL -> Settings.pinchHorizontalAction.value
        kind == PinchKind.SECONDARY && axis == Axis.HORIZONTAL -> Settings.twoFingerHorizontalAction.value
        else -> ContinuousAction.NONE
    }

    private fun onDragStart(event: GestureEvent.DragStart) {
        val key = DragKey(event.kind, event.axis)
        dragAccum[key] = 0f
        // SEEK uses lastSeekAtMs as a rate-limiter; reset it on start.
        if (continuousActionFor(event.kind, event.axis) == ContinuousAction.SEEK) {
            lastSeekAtMs = 0L
        }
    }

    private fun onDragDelta(event: GestureEvent.DragDelta) {
        val key = DragKey(event.kind, event.axis)
        val accumulated = (dragAccum[key] ?: 0f) + event.deltaNorm
        dragAccum[key] = accumulated

        when (continuousActionFor(event.kind, event.axis)) {
            ContinuousAction.NONE -> Unit
            ContinuousAction.VOLUME -> stepVolume(key, accumulated)
            ContinuousAction.SEEK -> stepSeek(key, accumulated)
            ContinuousAction.SCROLL -> ensureScrollLoop(event.totalNorm)
            ContinuousAction.SWIPE_HORIZONTAL -> ensureSwipeLoop(event.totalNorm)
        }
    }

    private fun onDragEnd(event: GestureEvent.DragEnd) {
        val key = DragKey(event.kind, event.axis)
        dragAccum.remove(key)
        // Stop any continuous loops associated with this drag — even if the
        // setting changed mid-drag, both loops belong to a single physical drag.
        if (event.axis == Axis.VERTICAL) stopContinuousScroll()
        if (event.axis == Axis.HORIZONTAL) stopContinuousSwipe()
    }

    // ---- Volume (continuous step) ----

    private fun stepVolume(key: DragKey, accumulated: Float) {
        var remaining = accumulated
        while (remaining >= VOLUME_STEP_NORM) {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER, // dy positive = drag down on screen = lower volume
                AudioManager.FLAG_SHOW_UI,
            )
            remaining -= VOLUME_STEP_NORM
        }
        while (remaining <= -VOLUME_STEP_NORM) {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI,
            )
            remaining += VOLUME_STEP_NORM
        }
        dragAccum[key] = remaining
    }

    // ---- Media seek (continuous step) ----

    private fun stepSeek(key: DragKey, accumulated: Float) {
        var remaining = accumulated
        val now = SystemClock.uptimeMillis()
        while (remaining >= SEEK_STEP_NORM) {
            // image dx positive = hand moved RIGHT in image = user's LEFT → rewind
            if (now - lastSeekAtMs >= SEEK_MIN_INTERVAL_MS) {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_REWIND)
                lastSeekAtMs = now
            }
            remaining -= SEEK_STEP_NORM
        }
        while (remaining <= -SEEK_STEP_NORM) {
            if (now - lastSeekAtMs >= SEEK_MIN_INTERVAL_MS) {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                lastSeekAtMs = now
            }
            remaining += SEEK_STEP_NORM
        }
        dragAccum[key] = remaining
    }

    // ---- Continuous vertical scroll loop ----

    private fun ensureScrollLoop(totalNorm: Float) {
        if (continuousScrollJob?.isActive == true) return
        // image dy positive = drag DOWN on screen = scroll content DOWN.
        val direction = if (totalNorm >= 0f) ScrollDirection.DOWN else ScrollDirection.UP
        continuousScrollJob = scope.launch {
            val (w, h) = screenSize()
            val cx = w / 2f
            val yTop = h * 0.30f
            val yBottom = h * 0.48f
            val (segStartY, segEndY) = when (direction) {
                ScrollDirection.UP -> yBottom to yTop
                ScrollDirection.DOWN -> yTop to yBottom
            }
            while (isActive) {
                val path = Path().apply {
                    moveTo(cx, segStartY)
                    lineTo(cx, segEndY)
                }
                val stroke = GestureDescription.StrokeDescription(
                    path, 0L, SCROLL_SEGMENT_DURATION_MS
                )
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val completed = CompletableDeferred<Unit>()
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription) { completed.complete(Unit) }
                    override fun onCancelled(g: GestureDescription) { completed.complete(Unit) }
                }, null)
                completed.await()
            }
        }
    }

    private fun stopContinuousScroll() {
        continuousScrollJob?.cancel()
        continuousScrollJob = null
    }

    // ---- Continuous horizontal swipe loop ----

    private fun ensureSwipeLoop(totalNorm: Float) {
        if (continuousSwipeJob?.isActive == true) return
        // image dx positive = hand moved RIGHT in image = user's LEFT → swipe LEFT.
        val direction = if (totalNorm >= 0f) SwipeDirection.LEFT else SwipeDirection.RIGHT
        continuousSwipeJob = scope.launch {
            val (w, h) = screenSize()
            val cy = h * 0.55f
            val (segStartX, segEndX) = when (direction) {
                SwipeDirection.LEFT -> 0.75f * w to 0.25f * w
                SwipeDirection.RIGHT -> 0.25f * w to 0.75f * w
            }
            while (isActive) {
                val path = Path().apply {
                    moveTo(segStartX, cy)
                    lineTo(segEndX, cy)
                }
                val stroke = GestureDescription.StrokeDescription(
                    path, 0L, SWIPE_SEGMENT_DURATION_MS
                )
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val completed = CompletableDeferred<Unit>()
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription) { completed.complete(Unit) }
                    override fun onCancelled(g: GestureDescription) { completed.complete(Unit) }
                }, null)
                completed.await()
            }
        }
    }

    private fun stopContinuousSwipe() {
        continuousSwipeJob?.cancel()
        continuousSwipeJob = null
    }

    private fun stopAllContinuous() {
        stopContinuousScroll()
        stopContinuousSwipe()
        dragAccum.clear()
    }

    private fun screenSize(): Pair<Float, Float> {
        val (w, h) = ScreenSize.of(this)
        return w.toFloat() to h.toFloat()
    }

    private data class DragKey(val kind: PinchKind, val axis: Axis)
    private enum class VerticalSwipe { UP, DOWN }
    private enum class SwipeDirection { LEFT, RIGHT }
    private enum class ScrollDirection { UP, DOWN }

    private companion object {
        const val TAG = "ImaaA11y"
        const val TAP_DURATION_MS = 80L
        const val LONG_PRESS_DURATION_MS = 800L

        // Single-stroke flick swipe: 50% of screen height in 250ms (fling speed).
        const val FLICK_STROKE_DURATION_MS = 250L

        const val SCROLL_SEGMENT_DURATION_MS = 600L
        const val SWIPE_SEGMENT_DURATION_MS = 350L

        const val VOLUME_STEP_NORM = 0.04f
        const val SEEK_STEP_NORM = 0.10f
        const val SEEK_MIN_INTERVAL_MS = 250L
    }
}
