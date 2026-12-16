package com.imaa.gestures.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.imaa.gestures.gesture.CursorState
import kotlin.math.roundToInt

/**
 * Tiny circular overlay drawn over every app via TYPE_APPLICATION_OVERLAY.
 *
 * Visual:
 *   - 28 dp diameter circle.
 *   - Idle: white fill at 45% opacity, thin black ring at 70% opacity.
 *   - Pressing: white fill at 85% opacity, thicker blue ring, scaled to 80%.
 *
 * Visibility:
 *   - In Anchored mode the cursor's [CursorState.isVisible] flips on pinch /
 *     hand-closing and off when the hand opens; we fade the view alpha on
 *     each transition so the dot doesn't pop.
 *   - In Free mode it stays visible whenever the hand is in frame; the fade
 *     animates in once, then updates layout each frame.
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

    /**
     * Push the latest cursor state. Mirrors X for the front camera. Adds the
     * view to the window the first time it is called and keeps the layout in
     * sync afterwards. [CursorState.isVisible] drives a 150 ms alpha fade.
     */
    fun update(state: CursorState) {
        if (!Settings.canDrawOverlays(context)) return
        val wm = windowManager ?: return

        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        // Mirror X: front-camera image is flipped relative to the user.
        val centerX = ((1f - state.xNorm) * screenW).roundToInt()
        val centerY = (state.yNorm * screenH).roundToInt()

        params.x = (centerX - sizePx / 2).coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
        params.y = (centerY - sizePx / 2).coerceIn(0, (screenH - sizePx).coerceAtLeast(0))

        if (state.isPressed != lastPressed) {
            view.background = createBackground(state.isPressed)
            view.scaleX = if (state.isPressed) 0.80f else 1f
            view.scaleY = if (state.isPressed) 0.80f else 1f
            lastPressed = state.isPressed
        }

        try {
            if (!attached) {
                wm.addView(view, params)
                attached = true
            } else {
                wm.updateViewLayout(view, params)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "overlay update failed: ${t.message}")
            attached = false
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

    fun hide() {
        val wm = windowManager ?: return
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
        const val FADE_DURATION_MS = 150L
    }
}
