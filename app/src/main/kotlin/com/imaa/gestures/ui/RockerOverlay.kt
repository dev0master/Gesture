package com.imaa.gestures.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.imaa.gestures.gesture.GestureDetector.RockerState
import kotlin.math.roundToInt

/**
 * Three-circle vertical indicator drawn on the LEFT edge of the screen via
 * TYPE_APPLICATION_OVERLAY. Shows which rocker state is currently active:
 *
 *   ●  top    → ScrollUp   (blue)
 *   ●  middle → Neutral    (grey)
 *   ●  bottom → ScrollDown (orange)
 *
 * The active circle is filled + ringed white + slightly enlarged. Inactive
 * circles are a dim outline. The overlay is hidden entirely while the rocker
 * state is [RockerState.Inactive].
 *
 * Lifetime is owned by [com.imaa.gestures.service.GestureForegroundService].
 */
class RockerOverlay(private val context: Context) {

    private val windowManager: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private val density = context.resources.displayMetrics.density
    private val circleDiameterPx = (22 * density).roundToInt()
    private val circleSpacingPx = (28 * density).roundToInt()
    private val widthPx = (40 * density).roundToInt()
    private val heightPx =
        circleDiameterPx * 3 + circleSpacingPx * 2 + (8 * density).roundToInt()

    private val view = RockerView(context)

    private val params = WindowManager.LayoutParams(
        widthPx,
        heightPx,
        overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        x = (12 * density).roundToInt()
        y = 0
    }

    private var attached: Boolean = false
    private var currentState: RockerState = RockerState.Inactive

    fun setState(state: RockerState) {
        if (state == currentState) return
        currentState = state
        if (state == RockerState.Inactive) {
            hide()
        } else {
            view.activeState = state
            view.invalidate()
            ensureAttached()
        }
    }

    fun hide() {
        val wm = windowManager ?: return
        if (!attached) return
        try {
            wm.removeView(view)
        } catch (t: Throwable) {
            Log.w(TAG, "rocker remove failed: ${t.message}")
        }
        attached = false
    }

    fun release() = hide()

    private fun ensureAttached() {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(context)) return
        try {
            if (!attached) {
                wm.addView(view, params)
                attached = true
            } else {
                wm.updateViewLayout(view, params)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "rocker attach failed: ${t.message}")
            attached = false
        }
    }

    private inner class RockerView(ctx: Context) : View(ctx) {
        var activeState: RockerState = RockerState.Neutral

        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 255, 255, 255)
            strokeWidth = 2 * density
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val r = circleDiameterPx / 2f
            val cy0 = r + 4 * density
            val cy1 = cy0 + circleDiameterPx + circleSpacingPx
            val cy2 = cy1 + circleDiameterPx + circleSpacingPx

            canvas.drawLine(cx, cy0, cx, cy2, linePaint)

            drawCircle(canvas, cx, cy0, r, COLOR_TOP, activeState == RockerState.ScrollUp)
            drawCircle(canvas, cx, cy1, r, COLOR_MID, activeState == RockerState.Neutral)
            drawCircle(canvas, cx, cy2, r, COLOR_BOTTOM, activeState == RockerState.ScrollDown)
        }

        private fun drawCircle(
            c: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            color: Int,
            active: Boolean,
        ) {
            if (active) {
                fillPaint.color = color
                fillPaint.alpha = 230
                c.drawCircle(cx, cy, r * 1.10f, fillPaint)
                ringPaint.color = Color.WHITE
                ringPaint.alpha = 255
                c.drawCircle(cx, cy, r * 1.10f, ringPaint)
            } else {
                fillPaint.color = color
                fillPaint.alpha = 60
                c.drawCircle(cx, cy, r * 0.85f, fillPaint)
                ringPaint.color = color
                ringPaint.alpha = 200
                c.drawCircle(cx, cy, r * 0.85f, ringPaint)
            }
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
        const val TAG = "RockerOverlay"
        // Top = blue (matches imaa primary), middle = neutral grey, bottom = orange.
        val COLOR_TOP: Int = Color.rgb(31, 111, 235)
        val COLOR_MID: Int = Color.rgb(180, 180, 180)
        val COLOR_BOTTOM: Int = Color.rgb(245, 124, 0)
    }
}
