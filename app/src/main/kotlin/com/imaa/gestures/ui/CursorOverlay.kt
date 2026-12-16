package com.imaa.gestures.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.imaa.gestures.gesture.CursorState
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Tiny circular overlay drawn over every app via TYPE_APPLICATION_OVERLAY.
 *
 * Visual:
 *   - 28 dp diameter circle.
 *   - Idle: white fill at 45% opacity, thin black ring at 70% opacity.
 *   - Pressing: white fill at 85% opacity, thicker blue ring, scaled to 80%.
 *
<<<<<<< HEAD
 * Visibility:
 *   - In Anchored mode the cursor's [CursorState.isVisible] flips on pinch /
 *     hand-closing and off when the hand opens; we fade the view alpha on
 *     each transition so the dot doesn't pop.
 *   - In Free mode it stays visible whenever the hand is in frame; the fade
 *     animates in once, then updates layout each frame.
=======
 * Positions are screen pixels from [com.imaa.gestures.gesture.PointerController];
 * the dot glides toward each new position on every display frame.
 *
 * Lifetime is owned by [com.imaa.gestures.service.GestureForegroundService] —
 * it's added when the first hand frame arrives and removed when the service
 * stops or the hand has been gone for a short timeout.
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
 */
class CursorOverlay(private val context: Context) {

    private val windowManager: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private val density = context.resources.displayMetrics.density
    private val sizePx = (28 * density).roundToInt()
    private val borderPx = (1.5f * density).roundToInt().coerceAtLeast(1)

    private val view: View = View(context).apply {
        background = createBackground(pressed = false)
        alpha = 0f
    }

    private val params = WindowManager.LayoutParams(
        sizePx,
        sizePx,
        overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            // Position in full-screen coordinates, the same space taps use.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
    }

    private var attached: Boolean = false
    private var lastPressed: Boolean = false
    private var lastVisible: Boolean = false
    private var lastUpdateMs: Long = 0L

    // Glide: camera frames arrive ~12x/s; the dot eases toward the latest
    // target on every display frame so it moves fluidly instead of hopping.
    private var targetX = 0f
    private var targetY = 0f
    private var currentX = 0f
    private var currentY = 0f
    private var lastFrameNanos = 0L
    private var gliding = false
    private val choreographer = Choreographer.getInstance()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!attached) {
                gliding = false
                return
            }
            val dtMs = if (lastFrameNanos == 0L) 16f else (frameTimeNanos - lastFrameNanos) / 1_000_000f
            lastFrameNanos = frameTimeNanos
            // Time-based easing (same feel at 60, 90 or 120 Hz).
            val k = 1f - exp(-dtMs / GLIDE_TIME_CONSTANT_MS)
            currentX += (targetX - currentX) * k
            currentY += (targetY - currentY) * k
            val done = abs(targetX - currentX) < 0.5f && abs(targetY - currentY) < 0.5f
            if (done) {
                currentX = targetX
                currentY = targetY
            }
            applyPosition()
            if (done) {
                gliding = false
                lastFrameNanos = 0L
            } else {
                choreographer.postFrameCallback(this)
            }
        }
    }

    /**
<<<<<<< HEAD
     * Push the latest cursor state. Mirrors X for the front camera. Adds the
     * view to the window the first time it is called and keeps the layout in
     * sync afterwards. [CursorState.isVisible] drives a 150 ms alpha fade.
=======
     * Move the dot toward the given screen position (pixels). Adds the view
     * the first time it is called; afterwards the dot glides to each new target.
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
     */
    fun update(state: CursorState) {
        if (!Settings.canDrawOverlays(context)) return
        val wm = windowManager ?: return

        targetX = state.x
        targetY = state.y

        if (state.isPressed != lastPressed) {
            view.background = createBackground(state.isPressed)
            view.scaleX = if (state.isPressed) 0.80f else 1f
            view.scaleY = if (state.isPressed) 0.80f else 1f
            lastPressed = state.isPressed
        }

        if (!attached) {
            currentX = targetX
            currentY = targetY
            setParamsFromCurrent()
            try {
                wm.addView(view, params)
                attached = true
            } catch (t: Throwable) {
                Log.w(TAG, "overlay add failed: ${t.message}")
                attached = false
                return
            }
        }
        if (!gliding) {
            gliding = true
            lastFrameNanos = 0L
            choreographer.postFrameCallback(frameCallback)
        }

        if (attached && state.isVisible != lastVisible) {
            view.animate().cancel()
            view.animate()
                .alpha(if (state.isVisible) 1f else 0f)
                .setDuration(FADE_DURATION_MS)
                .start()
            lastVisible = state.isVisible
        }

        lastUpdateMs = SystemClock.uptimeMillis()
    }

    private fun setParamsFromCurrent() {
        val (screenW, screenH) = ScreenSize.of(context)
        params.x = (currentX.roundToInt() - sizePx / 2).coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
        params.y = (currentY.roundToInt() - sizePx / 2).coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
    }

    private fun applyPosition() {
        val wm = windowManager ?: return
        val oldX = params.x
        val oldY = params.y
        setParamsFromCurrent()
        if (params.x == oldX && params.y == oldY) return
        try {
            wm.updateViewLayout(view, params)
        } catch (t: Throwable) {
            Log.w(TAG, "overlay update failed: ${t.message}")
            attached = false
        }
    }

    fun hide() {
        val wm = windowManager ?: return
        choreographer.removeFrameCallback(frameCallback)
        gliding = false
        if (!attached) return
        try {
            view.animate().cancel()
            wm.removeView(view)
        } catch (t: Throwable) {
            Log.w(TAG, "overlay remove failed: ${t.message}")
        }
        attached = false
        lastPressed = false
        lastVisible = false
        view.alpha = 0f
    }

    fun release() = hide()

    private fun createBackground(pressed: Boolean): GradientDrawable {
        val fillAlpha = if (pressed) 220 else 115 // ~85% vs ~45%
        val strokeColor = if (pressed) {
            Color.argb(220, 31, 111, 235) // imaa primary
        } else {
            Color.argb(180, 0, 0, 0)
        }
        val strokeWidth = if (pressed) (borderPx * 1.5f).roundToInt() else borderPx
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(fillAlpha, 255, 255, 255))
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private companion object {
        const val TAG = "CursorOverlay"
<<<<<<< HEAD
        const val FADE_DURATION_MS = 150L
=======
        // ~63% of the remaining distance is covered every 40 ms.
        const val GLIDE_TIME_CONSTANT_MS = 40f
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
    }
}
