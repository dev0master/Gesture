package com.imaa.gestures.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult

/**
 * Thin wrapper around MediaPipe's HandLandmarker in LIVE_STREAM mode.
 *
 *  - Rotates each ImageProxy upright **before** handing it to MediaPipe and
 *    passes no ImageProcessingOptions. We tried using `setRotationDegrees`
 *    but the returned landmark coordinates didn't reflect the rotation in
 *    the version we're on, which made the cursor's X and Y axes appear
 *    swapped. Rotating the bitmap is what the official MediaPipe sample
 *    does and is unambiguous.
 *  - Closes each ImageProxy after enqueueing — the frame is fully consumed
 *    by the time `detectAsync` returns.
 *  - Timestamps must be strictly increasing for LIVE_STREAM mode; we coerce
 *    them in case two frames share the same SystemClock millisecond.
 */
class HandLandmarkerHelper(
    context: Context,
    /** Called with the result and the (upright) image's width and height. */
    private val onResult: (HandLandmarkerResult, Int, Int) -> Unit,
) {

    private val handLandmarker: HandLandmarker
    private var lastTimestampMs: Long = 0L

    init {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET_PATH)
            .setDelegate(Delegate.CPU)
            .build()

        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setResultListener { result, input -> onResult(result, input.width, input.height) }
            .setErrorListener { e -> Log.e(TAG, "MediaPipe error", e) }
            .build()

        handLandmarker = HandLandmarker.createFromOptions(context, options)
        Log.i(TAG, "HandLandmarker initialized (CPU, 1 hand, LIVE_STREAM)")
    }

    fun detectAsync(image: ImageProxy) {
        try {
            val source = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            val upright = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            } else {
                source
            }
            val mpImage = BitmapImageBuilder(upright).build()

            var ts = SystemClock.uptimeMillis()
            if (ts <= lastTimestampMs) ts = lastTimestampMs + 1
            lastTimestampMs = ts

            handLandmarker.detectAsync(mpImage, ts)
        } catch (t: Throwable) {
            Log.e(TAG, "detectAsync failed", t)
        } finally {
            image.close()
        }
    }

    fun close() {
        try {
            handLandmarker.close()
        } catch (t: Throwable) {
            Log.w(TAG, "close failed: ${t.message}")
        }
    }

    private companion object {
        const val TAG = "HandLandmarker"
        // MediaPipe's Android resource resolver requires the asset path to
        // contain a slash (resource_util_android.cc enforces this with a
        // RET_CHECK), so we keep the model under a `models/` subdirectory
        // of `assets/` rather than at the root.
        const val MODEL_ASSET_PATH = "models/hand_landmarker.task"
    }
}
