package com.imaa.gestures.service

import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.imaa.gestures.camera.CameraSource
import com.imaa.gestures.gesture.GestureBus
import com.imaa.gestures.gesture.GestureDetector
import com.imaa.gestures.ui.CursorOverlay
import com.imaa.gestures.ui.RockerOverlay
import com.imaa.gestures.vision.HandLandmarkerHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Owns the camera, the MediaPipe HandLandmarker, the GestureDetector, and
 * the on-screen cursor overlay.
 *
 *   CameraX frame
 *      └─► HandLandmarkerHelper.detectAsync (off-thread on MediaPipe's worker)
 *             └─► result callback
 *                    └─► GestureDetector.process → (cursor, event)
 *                           ├─► GestureBus.setCursor (drives overlay on main)
 *                           └─► GestureBus.emit (consumed by AccessibilityService)
 */
class GestureForegroundService : LifecycleService() {

    companion object {
        private const val TAG = "ImaaService"
        const val ACTION_STOP = "com.imaa.gestures.STOP"

        // Hide the overlay this long after the hand has left the frame so a
        // single dropped frame doesn't make the dot flicker.
        private const val OVERLAY_HIDE_DELAY_MS = 300L

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var cameraSource: CameraSource? = null
    private var handLandmarker: HandLandmarkerHelper? = null
    private val gestureDetector = GestureDetector()

    private var overlay: CursorOverlay? = null
    private var rockerOverlay: RockerOverlay? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideOverlayRunnable = Runnable { overlay?.hide() }
    private var cursorCollectionJob: Job? = null
    private var rockerCollectionJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()

        overlay = CursorOverlay(applicationContext)
        rockerOverlay = RockerOverlay(applicationContext)

        handLandmarker = HandLandmarkerHelper(applicationContext) { result ->
            val landmarks = result.landmarks().firstOrNull()
            if (landmarks == null) {
                // Feed empty landmarks through the detector so the rocker timeout
                // can fire ScrollStop if the hand is lost mid-scroll.
                val frame = gestureDetector.process(emptyList())
                GestureBus.setCursor(frame.cursor)
                GestureBus.setRocker(gestureDetector.currentRockerState)
                frame.event?.let { event ->
                    Log.i(TAG, "gesture detected: $event")
                    GestureBus.emit(event)
                }
                return@HandLandmarkerHelper
            }
            val frame = gestureDetector.process(landmarks)
            GestureBus.setCursor(frame.cursor)
            GestureBus.setRocker(gestureDetector.currentRockerState)
            frame.event?.let { event ->
                Log.i(TAG, "gesture detected: $event")
                GestureBus.emit(event)
            }
        }

        cursorCollectionJob = lifecycleScope.launch {
            GestureBus.cursor.collect { state ->
                mainHandler.removeCallbacks(hideOverlayRunnable)
                if (state != null) {
                    overlay?.update(state)
                } else {
                    mainHandler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
                }
            }
        }

        rockerCollectionJob = lifecycleScope.launch {
            GestureBus.rocker.collect { state -> rockerOverlay?.setState(state) }
        }

        cameraSource = CameraSource(applicationContext, this).apply {
            frameListener = CameraSource.FrameListener { image ->
                handLandmarker?.detectAsync(image) ?: image.close()
            }
            start()
        }

        isRunning = true
        Log.i(TAG, "service started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "stop requested")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        cursorCollectionJob?.cancel()
        cursorCollectionJob = null
        rockerCollectionJob?.cancel()
        rockerCollectionJob = null
        mainHandler.removeCallbacks(hideOverlayRunnable)

        cameraSource?.stop()
        cameraSource = null
        handLandmarker?.close()
        handLandmarker = null

        overlay?.release()
        overlay = null
        rockerOverlay?.release()
        rockerOverlay = null
        GestureBus.setCursor(null)
        GestureBus.setRocker(GestureDetector.RockerState.Inactive)

        isRunning = false
        Log.i(TAG, "service stopped")
        super.onDestroy()
    }

    private fun startInForeground() {
        val notification = NotificationFactory.build(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationFactory.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NotificationFactory.NOTIFICATION_ID, notification)
        }
    }
}
