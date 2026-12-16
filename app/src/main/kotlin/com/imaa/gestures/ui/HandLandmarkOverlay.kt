package com.imaa.gestures.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A small floating window at the bottom-center of the screen that draws the 21
 * MediaPipe hand landmarks + their bone connections as a green wireframe — like
 * Spatial Touch's (Reehee) live hand-tracking preview, but without any camera
 * feed.
 *
 * The view is mirrored on X so the wireframe matches the user's perspective
 * (their right hand appears on the right side of the overlay).
 *
 * Visibility / fade behaviour:
 *   - The view's alpha starts at 0. The first significant motion fades it in.
 *   - After [IDLE_FADE_DELAY_MS] without movement, it fades out.
 *   - When the hand leaves the frame, it fades out after [HAND_LOST_FADE_DELAY_MS].
 *   - Movement that exceeds [MOTION_THRESHOLD] re-arms the idle timer and (if
 *     hidden) fades the overlay back in.
 */
class HandLandmarkOverlay(private val context: Context) {

    private val windowManager: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private val density = context.resources.displayMetrics.density
    private val widthPx = (LANDMARK_OVERLAY_WIDTH_DP * density).roundToInt()
    private val heightPx = (LANDMARK_OVERLAY_HEIGHT_DP * density).roundToInt()
    private val marginBottom = (96 * density).roundToInt()

    private val view = LandmarkView(context).apply { alpha = 0f }
    private val handler = Handler(Looper.getMainLooper())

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
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        x = 0
        y = marginBottom
    }

    private var attached: Boolean = false

    // Motion tracking — drives the fade-out timer.
    private var lastTipX: Float = 0f
    private var lastTipY: Float = 0f
    private var hasLastSample: Boolean = false
    private var fadedIn: Boolean = false

    private val fadeOutRunnable = Runnable {
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(FADE_OUT_MS).start()
        fadedIn = false
    }

    /** Push the latest landmark frame. Pass null/empty to clear (hand left frame). */
    fun setLandmarks(landmarks: List<NormalizedLandmark>?) {
        view.setLandmarks(landmarks)

        if (landmarks == null || landmarks.size < 21) {
            // Hand is gone — schedule a quick fade-out, reset motion state.
            hasLastSample = false
            scheduleFadeOut(HAND_LOST_FADE_DELAY_MS)
            return
        }

        val tip = landmarks[INDEX_TIP_LM]
        val tipX = tip.x()
        val tipY = tip.y()

        val moved = if (hasLastSample) {
            val dx = tipX - lastTipX
            val dy = tipY - lastTipY
            sqrt(dx * dx + dy * dy) > MOTION_THRESHOLD
        } else {
            // First frame after the hand reappears counts as motion.
            true
        }
        lastTipX = tipX
        lastTipY = tipY
        hasLastSample = true

        if (moved) {
            if (!fadedIn) {
                view.animate().cancel()
                view.animate().alpha(1f).setDuration(FADE_IN_MS).start()
                fadedIn = true
            }
            scheduleFadeOut(IDLE_FADE_DELAY_MS)
        }
        // If the hand is still, the previously scheduled fade-out keeps ticking
        // down and will fire when IDLE_FADE_DELAY_MS elapses without motion.
    }

    fun show() {
        if (!Settings.canDrawOverlays(context)) return
        val wm = windowManager ?: return
        if (attached) return
        try {
            view.alpha = 0f
            fadedIn = false
            wm.addView(view, params)
            attached = true
        } catch (t: Throwable) {
            Log.w(TAG, "attach failed: ${t.message}")
        }
    }

    fun hide() {
        handler.removeCallbacks(fadeOutRunnable)
        view.animate().cancel()
        val wm = windowManager ?: return
        if (!attached) return
        try {
            wm.removeView(view)
        } catch (t: Throwable) {
            Log.w(TAG, "detach failed: ${t.message}")
        }
        attached = false
        fadedIn = false
        hasLastSample = false
    }

    fun release() = hide()

    private fun scheduleFadeOut(delayMs: Long) {
        handler.removeCallbacks(fadeOutRunnable)
        handler.postDelayed(fadeOutRunnable, delayMs)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    /**
     * Custom view that paints a translucent dark card with a green border and
     * the live hand wireframe on top. Re-renders whenever new landmarks arrive.
     */
    private class LandmarkView(context: Context) : View(context) {

        private val density = context.resources.displayMetrics.density

        private var landmarks: List<NormalizedLandmark>? = null

        private val bgPaint = Paint().apply {
            color = Color.argb(170, 8, 16, 12)
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val borderPaint = Paint().apply {
            color = Color.argb(180, 76, 217, 100) // soft green
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            isAntiAlias = true
        }
        private val pointPaint = Paint().apply {
            color = Color.argb(255, 90, 240, 130)
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val pointStrokePaint = Paint().apply {
            color = Color.argb(255, 18, 90, 40)
            style = Paint.Style.STROKE
            strokeWidth = 1.0f * density
            isAntiAlias = true
        }
        private val linePaint = Paint().apply {
            color = Color.argb(220, 76, 217, 100)
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * density
            isAntiAlias = true
            strokeCap = Paint.Cap.ROUND
        }

        private val cornerRadius = 14f * density
        private val pointRadius = 4f * density
        private val padding = 8f * density

        fun setLandmarks(lm: List<NormalizedLandmark>?) {
            landmarks = lm
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val rect = RectF(0f, 0f, w, h)

            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(
                RectF(0.75f, 0.75f, w - 0.75f, h - 0.75f),
                cornerRadius,
                cornerRadius,
                borderPaint,
            )

            val lm = landmarks
            if (lm == null || lm.size < 21) return

            val drawW = w - 2 * padding
            val drawH = h - 2 * padding

            // Mirror X so the wireframe matches the user's mirror-perspective:
            // user's right hand appears on the RIGHT side of the overlay.
            fun sx(landmark: NormalizedLandmark): Float =
                padding + (1f - landmark.x()) * drawW

            fun sy(landmark: NormalizedLandmark): Float =
                padding + landmark.y() * drawH

            // Bones first so dots paint on top.
            for ((a, b) in HAND_CONNECTIONS) {
                if (a >= lm.size || b >= lm.size) continue
                canvas.drawLine(sx(lm[a]), sy(lm[a]), sx(lm[b]), sy(lm[b]), linePaint)
            }

            // 21 joint dots.
            for (l in lm) {
                val cx = sx(l)
                val cy = sy(l)
                canvas.drawCircle(cx, cy, pointRadius, pointPaint)
                canvas.drawCircle(cx, cy, pointRadius, pointStrokePaint)
            }
        }

        companion object {
            // MediaPipe HAND_CONNECTIONS — 21 landmark indices joined into bones.
            private val HAND_CONNECTIONS: List<Pair<Int, Int>> = listOf(
                // Thumb
                0 to 1, 1 to 2, 2 to 3, 3 to 4,
                // Index
                0 to 5, 5 to 6, 6 to 7, 7 to 8,
                // Middle
                5 to 9, 9 to 10, 10 to 11, 11 to 12,
                // Ring
                9 to 13, 13 to 14, 14 to 15, 15 to 16,
                // Pinky
                13 to 17, 17 to 18, 18 to 19, 19 to 20,
                // Palm bridge
                0 to 17,
            )
        }
    }

    private companion object {
        const val TAG = "HandLandmarkOverlay"
        const val LANDMARK_OVERLAY_WIDTH_DP = 110f
        const val LANDMARK_OVERLAY_HEIGHT_DP = 146f

        // We track the index fingertip — sensitive to pinches AND to gross hand
        // movement. Wrist would miss small motions like pinches.
        const val INDEX_TIP_LM = 8

        // Per-frame motion threshold in normalized image units. ~0.8% of the
        // frame; sits comfortably above MediaPipe's noise floor.
        const val MOTION_THRESHOLD = 0.008f

        // Hand still for this long → fade out.
        const val IDLE_FADE_DELAY_MS = 2500L

        // Hand left frame → faster fade out.
        const val HAND_LOST_FADE_DELAY_MS = 600L

        const val FADE_IN_MS = 150L
        const val FADE_OUT_MS = 800L
    }
}
