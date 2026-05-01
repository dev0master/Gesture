package com.imaa.gestures.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.imaa.gestures.gesture.GestureBus
import com.imaa.gestures.gesture.GestureEvent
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
 * Subscribes to [GestureBus] and turns each gesture into a system-wide action.
 *
 *  Tap          → dispatchGesture() with a single zero-length stroke at the mapped point.
 *  ScrollStart  → starts a coroutine loop dispatching short slow swipes until ScrollStop.
 *  ScrollStop   → cancels the scroll loop.
 *  Back         → performGlobalAction(GLOBAL_ACTION_BACK).
 *
 * Front-camera coordinates are mirrored on X (the user's right hand appears on
 * the left of the camera image), so we flip xNorm before mapping to screen px.
 */
class GestureAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectionJob: Job? = null
    private var scrollJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "accessibility service connected")
        collectionJob?.cancel()
        collectionJob = scope.launch {
            GestureBus.events.collect { event -> handle(event) }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        collectionJob?.cancel()
        collectionJob = null
        stopContinuousScroll()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopContinuousScroll()
        scope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun handle(event: GestureEvent) {
        Log.i(TAG, "executing $event")
        when (event) {
            is GestureEvent.Tap -> dispatchTap(event.xNorm, event.yNorm)
            is GestureEvent.LongPress -> dispatchLongPress(event.xNorm, event.yNorm)
            is GestureEvent.ScrollStart -> startContinuousScroll(event.direction)
            GestureEvent.ScrollStop -> stopContinuousScroll()
            GestureEvent.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun dispatchTap(xNorm: Float, yNorm: Float) {
        dispatchPointStroke(xNorm, yNorm, TAP_DURATION_MS)
    }

    private fun dispatchLongPress(xNorm: Float, yNorm: Float) {
        dispatchPointStroke(xNorm, yNorm, LONG_PRESS_DURATION_MS)
    }

    private fun dispatchPointStroke(xNorm: Float, yNorm: Float, durationMs: Long) {
        val (w, h) = screenSize()
        val x = ((1f - xNorm) * w).coerceIn(0f, w - 1f) // mirror X for front camera
        val y = (yNorm * h).coerceIn(0f, h - 1f)

        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun startContinuousScroll(direction: GestureEvent.Direction) {
        stopContinuousScroll()
        scrollJob = scope.launch {
            val (w, h) = screenSize()
            val cx = w / 2f
            val yTop = h * 0.30f
            val yBottom = h * 0.48f
            // UP: content scrolls up = simulated finger swipes from bottom to top.
            val (segStartY, segEndY) = when (direction) {
                GestureEvent.Direction.UP -> yBottom to yTop
                GestureEvent.Direction.DOWN -> yTop to yBottom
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
        scrollJob?.cancel()
        scrollJob = null
    }

    private fun screenSize(): Pair<Float, Float> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val bounds = wm.maximumWindowMetrics.bounds
            return bounds.width().toFloat() to bounds.height().toFloat()
        }
        @Suppress("DEPRECATION")
        val dm = resources.displayMetrics
        return dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
    }

    private companion object {
        const val TAG = "ImaaA11y"
        const val TAP_DURATION_MS = 80L
        const val LONG_PRESS_DURATION_MS = 800L
        // Each chained scroll segment. ~0.30 screens/sec — intentionally slow per spec.
        const val SCROLL_SEGMENT_DURATION_MS = 600L
    }
}
