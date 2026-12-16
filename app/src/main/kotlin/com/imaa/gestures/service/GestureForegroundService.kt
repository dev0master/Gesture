package com.imaa.gestures.service

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.imaa.gestures.camera.CameraSource
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.imaa.gestures.gesture.CursorState
import com.imaa.gestures.gesture.GestureBus
import com.imaa.gestures.gesture.GestureDetector
import com.imaa.gestures.gesture.GestureEvent
<<<<<<< HEAD
import com.imaa.gestures.gesture.Settings
import com.imaa.gestures.ui.CursorOverlay
import com.imaa.gestures.ui.HandLandmarkOverlay
=======
import com.imaa.gestures.gesture.PointerController
import com.imaa.gestures.ui.CursorOverlay
import com.imaa.gestures.ui.PointerSettings
import com.imaa.gestures.ui.ScreenSize
import com.imaa.gestures.ui.RockerOverlay
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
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
<<<<<<< HEAD
 *                    └─► GestureDetector.process → (cursor, handVisible, event)
 *                           ├─► GestureBus.setCursor / setHandVisible / setDrag
 *                           └─► GestureBus.emit (consumed by AccessibilityService)
=======
 *                    ├─► GestureDetector.process → (pinch state, event)
 *                    └─► PointerController.update → cursor in screen pixels
 *                           ├─► GestureBus.setCursor (drives overlay on main)
 *                           └─► GestureBus.emit, taps at the cursor (AccessibilityService)
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
 */
class GestureForegroundService : LifecycleService() {

    companion object {
        private const val TAG = "ImaaService"
        const val ACTION_STOP = "com.imaa.gestures.STOP"

        // Hide the overlay this long after the hand has left the frame so a
        // single dropped frame doesn't make the dot flicker.
        private const val OVERLAY_HIDE_DELAY_MS = 300L

        private const val POINTER_LANDMARK = 5
        /** Knuckle may drift this fraction of a palm length and still count as still. */
        private const val STABILITY_RELATIVE = 0.25f

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var cameraSource: CameraSource? = null
    private var handLandmarker: HandLandmarkerHelper? = null
    // Track the index knuckle (landmark 5): it stays put while the fingertip
    // pinches, so the stillness gate isn't broken by the tap itself.
    private val gestureDetector = GestureDetector(
        pointerLandmark = POINTER_LANDMARK,
        stabilityRelative = STABILITY_RELATIVE,
    )
    private lateinit var pointer: PointerController
    private val speedListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PointerSettings.KEY_SPEED) pointer.speed = PointerSettings.speed(applicationContext)
    }

    private var overlay: CursorOverlay? = null
    private var handLandmarkOverlay: HandLandmarkOverlay? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideOverlayRunnable = Runnable { overlay?.hide() }
    private var cursorCollectionJob: Job? = null
    private var landmarksCollectionJob: Job? = null
    private var pointerModeJob: Job? = null
    private var smoothingJob: Job? = null
    private var dragActivationJob: Job? = null
    private var showLandmarksJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()

        Settings.init(applicationContext)
        overlay = CursorOverlay(applicationContext)
        handLandmarkOverlay = HandLandmarkOverlay(applicationContext)

<<<<<<< HEAD
        // If the MediaPipe model is missing or fails to load we stop the
        // service instead of letting the exception kill the whole app.
        handLandmarker = try {
            HandLandmarkerHelper(applicationContext) { result -> onLandmarkResult(result) }
        } catch (t: Throwable) {
            Log.e(TAG, "HandLandmarker init failed; stopping service", t)
            stopSelf()
            return
=======
        val (screenW, screenH) = ScreenSize.of(applicationContext)
        pointer = PointerController(screenW, screenH, PointerSettings.speed(applicationContext))
        PointerSettings.prefs(applicationContext).registerOnSharedPreferenceChangeListener(speedListener)

        handLandmarker = HandLandmarkerHelper(applicationContext) { result, imageW, imageH ->
            onHandResult(result.landmarks().firstOrNull(), imageW, imageH)
>>>>>>> 28ff98eb578e1f8265cf7e216d1eefee55eb90c6
        }

        cursorCollectionJob = lifecycleScope.launch {
            GestureBus.cursor.collect { state ->
                mainHandler.removeCallbacks(hideOverlayRunnable)
                if (state != null) {
                    overlay?.update(state)
                    if (!state.isVisible) {
                        mainHandler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
                    }
                } else {
                    mainHandler.postDelayed(hideOverlayRunnable, OVERLAY_HIDE_DELAY_MS)
                }
            }
        }

        // Live settings observers — flipping a preference updates the running detector
        // without restarting the service.
        pointerModeJob = lifecycleScope.launch {
            Settings.pointerMode.collect { mode ->
                gestureDetector.pointerMode = when (mode) {
                    Settings.PointerMode.ANCHORED -> GestureDetector.PointerMode.ANCHORED
                    Settings.PointerMode.FREE -> GestureDetector.PointerMode.FREE
                }
            }
        }
        smoothingJob = lifecycleScope.launch {
            Settings.freeSmoothingBeta.collect { beta ->
                gestureDetector.setFreeSmoothingBeta(beta)
            }
        }
        dragActivationJob = lifecycleScope.launch {
            Settings.dragActivationNorm.collect { value ->
                gestureDetector.dragActivationNorm = value
            }
        }
        showLandmarksJob = lifecycleScope.launch {
            Settings.showHandLandmarks.collect { enabled ->
                if (enabled) handLandmarkOverlay?.show()
                else handLandmarkOverlay?.hide()
            }
        }
        landmarksCollectionJob = lifecycleScope.launch {
            GestureBus.landmarks.collect { lm ->
                handLandmarkOverlay?.setLandmarks(lm)
            }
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

    /** Runs on MediaPipe's result thread. */
    private fun onHandResult(landmarks: List<NormalizedLandmark>?, imageW: Int, imageH: Int) {
        val now = SystemClock.uptimeMillis()
        // Empty landmarks still go through the detector so the rocker timeout
        // can fire ScrollStop if the hand is lost mid-scroll.
        val frame = gestureDetector.process(landmarks ?: emptyList(), now)

        if (landmarks == null || imageW <= 0 || imageH <= 0) {
            pointer.handLost()
            GestureBus.setCursor(null)
        } else {
            val (screenW, screenH) = ScreenSize.of(applicationContext)
            pointer.setScreenSize(screenW, screenH)
            val pressed = frame.cursor?.isPressed == true
            pointer.update(landmarks, imageW.toFloat() / imageH, pressed, now)
            GestureBus.setCursor(CursorState(pointer.x, pointer.y, pressed || pointer.frozen))
        }
        GestureBus.setRocker(gestureDetector.currentRockerState)

        // Taps land where the (locked) cursor is, not where the fingertip was.
        val event = when (val e = frame.event) {
            is GestureEvent.Tap -> GestureEvent.Tap(pointer.x, pointer.y)
            is GestureEvent.LongPress -> GestureEvent.LongPress(pointer.x, pointer.y)
            else -> e
        }
        event?.let {
            Log.i(TAG, "gesture detected: $it")
            GestureBus.emit(it)
        }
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
        PointerSettings.prefs(applicationContext).unregisterOnSharedPreferenceChangeListener(speedListener)
        cursorCollectionJob?.cancel()
        cursorCollectionJob = null
        landmarksCollectionJob?.cancel()
        landmarksCollectionJob = null
        pointerModeJob?.cancel()
        pointerModeJob = null
        smoothingJob?.cancel()
        smoothingJob = null
        dragActivationJob?.cancel()
        dragActivationJob = null
        showLandmarksJob?.cancel()
        showLandmarksJob = null
        mainHandler.removeCallbacks(hideOverlayRunnable)

        cameraSource?.stop()
        cameraSource = null
        handLandmarker?.close()
        handLandmarker = null

        overlay?.release()
        overlay = null
        handLandmarkOverlay?.release()
        handLandmarkOverlay = null
        GestureBus.setCursor(null)
        GestureBus.setHandVisible(false)
        GestureBus.setDrag(null)
        GestureBus.setLandmarks(null)

        isRunning = false
        Log.i(TAG, "service stopped")
        super.onDestroy()
    }

    private fun onLandmarkResult(result: HandLandmarkerResult) {
        val landmarks = result.landmarks().firstOrNull()
        // When the hand leaves the frame we still feed empty landmarks through
        // the detector so any active drag is force-released into a DragEnd event.
        val frame = if (landmarks == null) {
            gestureDetector.process(emptyList())
        } else {
            gestureDetector.process(landmarks)
        }
        GestureBus.setCursor(frame.cursor)
        GestureBus.setHandVisible(frame.handVisible)
        GestureBus.setLandmarks(landmarks)
        frame.event?.let { event ->
            Log.i(TAG, "gesture detected: $event")
            updateDragHud(event)
            GestureBus.emit(event)
        }
    }

    private fun updateDragHud(event: GestureEvent) {
        when (event) {
            is GestureEvent.DragStart ->
                GestureBus.setDrag(GestureBus.DragHud(event.kind, event.axis, 0f))
            is GestureEvent.DragDelta ->
                GestureBus.setDrag(GestureBus.DragHud(event.kind, event.axis, event.totalNorm))
            is GestureEvent.DragEnd ->
                GestureBus.setDrag(null)
            else -> Unit
        }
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
