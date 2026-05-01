package com.imaa.gestures.camera

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executor

/**
 * Front-camera ImageAnalysis pipeline. No Preview use case — we never render
 * the camera, which removes the GPU compositor cost and is the single biggest
 * battery saver in this design.
 *
 * Throttling note: CameraX has no direct FPS knob on ImageAnalysis. The sensor
 * still runs at its native rate, but we drop frames inside the analyzer so
 * downstream ML only runs at [targetFps]. Combined with
 * [ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST], no frames queue up.
 */
class CameraSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val targetFps: Int = 12,
) {

    fun interface FrameListener {
        fun onFrame(image: ImageProxy)
    }

    private val frameIntervalMs: Long = (1000L / targetFps).coerceAtLeast(1L)
    private var lastProcessedAtMs: Long = 0L

    private var framesSinceLastLog: Int = 0
    private var lastLogAtMs: Long = 0L

    private var analysisThread: HandlerThread? = null
    private var imageAnalysis: ImageAnalysis? = null

    var frameListener: FrameListener? = null

    fun start() {
        if (analysisThread != null) return

        val thread = HandlerThread("imaa-analysis").apply { start() }
        val executor = HandlerExecutor(Handler(thread.looper))
        analysisThread = thread

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                bind(providerFuture.get(), executor)
            } catch (t: Throwable) {
                Log.e(TAG, "failed to bind camera", t)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        try {
            ProcessCameraProvider.getInstance(context).get().unbindAll()
        } catch (t: Throwable) {
            Log.w(TAG, "unbind failed: ${t.message}")
        }
        imageAnalysis?.clearAnalyzer()
        imageAnalysis = null

        analysisThread?.quitSafely()
        analysisThread = null

        framesSinceLastLog = 0
        lastLogAtMs = 0L
        lastProcessedAtMs = 0L
    }

    private fun bind(provider: ProcessCameraProvider, executor: Executor) {
        provider.unbindAll()

        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    TARGET_RESOLUTION,
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                )
            )
            .build()

        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolutionSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
            .also { it.setAnalyzer(executor, ::analyzeFrame) }

        imageAnalysis = analysis

        val selector = CameraSelector.Builder()
            .requireLensFacing(CameraSelector.LENS_FACING_FRONT)
            .build()

        provider.bindToLifecycle(lifecycleOwner, selector, analysis)
        Log.i(
            TAG,
            "bound: front camera, target=$TARGET_RESOLUTION, throttle=${targetFps}fps"
        )
    }

    private fun analyzeFrame(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessedAtMs < frameIntervalMs) {
            image.close()
            return
        }
        lastProcessedAtMs = now

        framesSinceLastLog++
        if (lastLogAtMs == 0L) lastLogAtMs = now
        val elapsed = now - lastLogAtMs
        if (elapsed >= 1000L) {
            val fps = framesSinceLastLog * 1000.0 / elapsed
            Log.i(
                TAG,
                "frame analyzed @${"%.1f".format(fps)} fps, size=${image.width}x${image.height}"
            )
            framesSinceLastLog = 0
            lastLogAtMs = now
        }

        val listener = frameListener
        if (listener != null) {
            // Wave 2: HandLandmarkerHelper will close the image after MediaPipe consumes it.
            try {
                listener.onFrame(image)
            } catch (t: Throwable) {
                Log.e(TAG, "frame listener threw", t)
                image.close()
            }
        } else {
            image.close()
        }
    }

    private class HandlerExecutor(private val handler: Handler) : Executor {
        override fun execute(command: Runnable) {
            if (!handler.post(command)) {
                throw IllegalStateException("imaa-analysis looper has shut down")
            }
        }
    }

    companion object {
        private const val TAG = "CameraSource"
        private val TARGET_RESOLUTION = Size(480, 640)
    }
}
