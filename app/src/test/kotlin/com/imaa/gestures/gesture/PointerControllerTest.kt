package com.imaa.gestures.gesture

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

/**
 * Behavioral tests for the phone pointer, mirroring desktop/tests/test_pointer.py:
 * steady taps, distance invariance, jitter rejection. Uses a synthetic hand.
 */
class PointerControllerTest {

    private companion object {
        /** Upright portrait camera frame (CameraX analysis 480×640). */
        const val ASPECT = 480f / 640f
        const val SCREEN_W = 1080
        const val SCREEN_H = 2400
        /** The service throttles analysis to ~12 fps. */
        const val FRAME_MS = 83L

        // Canonical right hand, palm to the camera, index up. Units: palm
        // lengths (wrist → middle knuckle = 1); y grows downward.
        val OPEN = arrayOf(
            0.0f to 0.5f,
            -0.35f to 0.30f, -0.55f to 0.05f, -0.65f to -0.15f, -0.75f to -0.35f, // thumb
            -0.30f to -0.45f, -0.32f to -0.80f, -0.34f to -1.10f, -0.35f to -1.35f, // index
            0.0f to -0.50f, 0.0f to -0.60f, 0.0f to -0.45f, 0.0f to -0.40f, // middle (curled)
            0.25f to -0.45f, 0.25f to -0.55f, 0.25f to -0.42f, 0.25f to -0.35f, // ring (curled)
            0.45f to -0.35f, 0.45f to -0.42f, 0.43f to -0.32f, 0.42f to -0.25f, // pinky (curled)
        )
        // MediaPipe landmarks of a real pointing hand (normalized image
        // coordinates). The thumb rests on the curled middle finger.
        val REAL_POINTING = arrayOf(
            0.479f to 0.742f, 0.540f to 0.662f, 0.577f to 0.561f,
            0.526f to 0.502f, 0.443f to 0.495f, 0.473f to 0.439f,
            0.480f to 0.329f, 0.484f to 0.258f, 0.473f to 0.196f,
            0.391f to 0.472f, 0.418f to 0.422f, 0.458f to 0.524f,
            0.451f to 0.555f, 0.331f to 0.518f, 0.357f to 0.487f,
            0.408f to 0.574f, 0.400f to 0.592f, 0.278f to 0.574f,
            0.309f to 0.540f, 0.355f to 0.592f, 0.348f to 0.610f,
        )

        val PINCH_INDEX_TIP = -0.60f to -0.75f
        val PINCH_THUMB_TIP = -0.62f to -0.72f
        val PINCH_INDEX_DIP = -0.50f to -0.85f

        fun lerp(a: Pair<Float, Float>, b: Pair<Float, Float>, k: Float) =
            (a.first + (b.first - a.first) * k) to (a.second + (b.second - a.second) * k)

        /**
         * Hand centered at ([cx], [cy]) in normalized image coordinates; [scale]
         * is palm length as a fraction of image height; [pinch] 0 = open, 1 = touching.
         */
        fun hand(
            cx: Float, cy: Float, scale: Float,
            pinch: Float = 0f, noisePx: Float = 0f, rng: Random? = null,
        ): List<NormalizedLandmark> {
            val pts = OPEN.copyOf()
            pts[8] = lerp(OPEN[8], PINCH_INDEX_TIP, pinch)
            pts[7] = lerp(OPEN[7], PINCH_INDEX_DIP, pinch)
            pts[4] = lerp(OPEN[4], PINCH_THUMB_TIP, pinch)
            return pts.map { (ox, oy) ->
                var x = cx + ox * scale / ASPECT
                var y = cy + oy * scale
                if (noisePx > 0f && rng != null) {
                    x += (rng.nextGaussian() * noisePx / 480).toFloat()
                    y += (rng.nextGaussian() * noisePx / 640).toFloat()
                }
                NormalizedLandmark.create(x, y, 0f)
            }
        }
    }

    /** Detector + pointer wired like GestureForegroundService. */
    private class Rig(speed: Float = 1f) {
        val det = GestureDetector(pointerLandmark = 5, stabilityRelative = 0.25f)
        val ptr = PointerController(SCREEN_W, SCREEN_H, speed)
        var t = 10_000L
        val events = mutableListOf<GestureEvent>()

        fun frame(lm: List<NormalizedLandmark>?): Pair<Float, Float>? {
            t += FRAME_MS
            val r = det.process(lm ?: emptyList(), t)
            r.event?.let { events += it }
            if (lm == null) {
                ptr.handLost()
                return null
            }
            ptr.update(lm, ASPECT, r.cursor?.isPressed == true, t)
            return ptr.x to ptr.y
        }
    }

    private fun clickDrift(scale: Float, noisePx: Float): Pair<Rig, Float> {
        val rng = Random(1)
        val rig = Rig()
        var before = 0f to 0f
        repeat(20) { before = rig.frame(hand(0.5f, 0.55f, scale, 0f, noisePx, rng))!! }
        val positions = mutableListOf<Pair<Float, Float>>()
        for (i in 1..8) positions += rig.frame(hand(0.5f, 0.55f, scale, i / 8f, noisePx, rng))!!
        repeat(4) { positions += rig.frame(hand(0.5f, 0.55f, scale, 1f, noisePx, rng))!! }
        for (i in 7 downTo 0) positions += rig.frame(hand(0.5f, 0.55f, scale, i / 8f, noisePx, rng))!!
        val drift = positions.maxOf { hypot(it.first - before.first, it.second - before.second) }
        return rig to drift
    }

    @Test
    fun tapDoesNotMovePointer_closeAndFar() {
        for (scale in floatArrayOf(0.40f, 0.25f, 0.12f)) {
            val (rig, drift) = clickDrift(scale, noisePx = 0.8f)
            println("tap drift at scale $scale: $drift px")
            assertEquals("taps at scale $scale: ${rig.events}", 1, rig.events.count { it is GestureEvent.Tap })
            assertTrue("pointer moved ${drift}px while tapping (scale $scale)", drift < 2f)
        }
    }

    @Test
    fun thumbRestingOnCurledMiddleIsNotAPinch() {
        val rig = Rig()
        fun pointing(shift: Float) =
            REAL_POINTING.map { (x, y) -> NormalizedLandmark.create(x + shift, y, 0f) }
        var start = 0f to 0f
        repeat(15) { start = rig.frame(pointing(0f))!! }
        var end = start
        for (i in 1..15) end = rig.frame(pointing(-0.01f * i))!!
        assertTrue("unexpected events: ${rig.events}", rig.events.isEmpty())
        assertTrue("pointer must follow the hand", end.first - start.first > 50f)
    }

    @Test
    fun thumbAndMiddlePinchStillDragsSideways() {
        val rig = Rig()
        fun pinched(shift: Float) = hand(0.5f + shift, 0.55f, 0.25f).toMutableList().also {
            val touch = NormalizedLandmark.create(0.5f + shift - 0.60f * 0.25f / ASPECT, 0.55f - 0.75f * 0.25f, 0f)
            it[4] = touch
            it[12] = touch
        }
        repeat(15) { rig.frame(hand(0.5f, 0.55f, 0.25f)) }
        repeat(2) { rig.frame(pinched(0f)) }
        for (i in 1..5) rig.frame(pinched(0.03f * i))
        repeat(3) { rig.frame(hand(0.65f, 0.55f, 0.25f)) }
        val start = rig.events.first() as GestureEvent.DragStart
        assertEquals(PinchKind.SECONDARY, start.kind)
        assertEquals(Axis.HORIZONTAL, start.axis)
        assertTrue(rig.events.last() is GestureEvent.DragEnd)
    }

    @Test
    fun tapIsDeliveredAtLockedPointer() {
        val rig = Rig()
        var before = 0f to 0f
        repeat(20) { before = rig.frame(hand(0.5f, 0.55f, 0.25f))!! }
        for (i in 1..8) rig.frame(hand(0.5f, 0.55f, 0.25f, i / 8f))
        repeat(4) { rig.frame(hand(0.5f, 0.55f, 0.25f, 1f)) }
        for (i in 7 downTo 0) rig.frame(hand(0.5f, 0.55f, 0.25f, i / 8f))
        // The service rewrites Tap positions to the pointer; it must not have moved.
        assertEquals(before.first, rig.ptr.x, 0.5f)
        assertEquals(before.second, rig.ptr.y, 0.5f)
    }

    @Test
    fun longPressIsSteady() {
        val rng = Random(3)
        val rig = Rig()
        var before = 0f to 0f
        repeat(20) { before = rig.frame(hand(0.5f, 0.55f, 0.3f, 0f, 0.8f, rng))!! }
        val pts = (1 until 40).map { rig.frame(hand(0.5f, 0.55f, 0.3f, minOf(1f, it / 8f), 0.8f, rng))!! }
        assertTrue(rig.events.toString(), rig.events.any { it is GestureEvent.LongPress })
        assertTrue(pts.maxOf { hypot(it.first - before.first, it.second - before.second) } < 2f)
    }

    private fun sweep(scale: Float, palms: Float = 0.3f, seconds: Float = 0.6f, speed: Float = 1f): Float {
        val rig = Rig(speed)
        var start = 0f to 0f
        repeat(15) { start = rig.frame(hand(0.5f, 0.55f, scale))!! }
        val n = (seconds * 1000 / FRAME_MS).toInt()
        var end = start
        for (i in 1..n) {
            val dx = palms * scale / ASPECT * i / n
            end = rig.frame(hand(0.5f - dx, 0.55f, scale))!! // hand moves to the user's right
        }
        repeat(10) { end = rig.frame(hand(0.5f - palms * scale / ASPECT, 0.55f, scale))!! }
        return end.first - start.first
    }

    @Test
    fun sameMotionSameDistance_nearOrFar() {
        val near = sweep(0.35f, palms = 0.6f)
        val far = sweep(0.12f, palms = 0.6f)
        println("6 cm sweep: near=$near px, far=$far px, ratio=${far / near}")
        assertTrue("hand motion should move the pointer, got $near", near > 200f)
        assertEquals(1.0f, far / near, 0.1f)
    }

    @Test
    fun restingHandDoesNotJitter() {
        // 2 px of landmark noise at 12 fps. Normal distance: under 4 px. A very
        // far hand (palm = 10% of the frame) may wander a few px: under 12 px,
        // i.e. < 1 mm on a ~420 dpi phone, far below a 48 dp touch target.
        for ((scale, limit) in listOf(0.30f to 4f, 0.10f to 12f)) {
            val rng = Random(7)
            val rig = Rig()
            val pts = (0 until 100).map { rig.frame(hand(0.5f, 0.55f, scale, 0f, 2f, rng))!! }.drop(10)
            val spreadX = pts.maxOf { it.first } - pts.minOf { it.first }
            val spreadY = pts.maxOf { it.second } - pts.minOf { it.second }
            println("resting jitter at scale $scale: x=$spreadX y=$spreadY px")
            assertTrue("x jitter $spreadX at scale $scale", spreadX < limit)
            assertTrue("y jitter $spreadY at scale $scale", spreadY < limit)
        }
    }

    @Test
    fun speedSettingScalesMotion() {
        val base = sweep(0.25f)
        val fast = sweep(0.25f, speed = 2f)
        assertTrue("sweep must not hit the screen edge", fast + SCREEN_W / 2f < SCREEN_W)
        assertEquals(2.0f, fast / base, 0.1f)
    }

    @Test
    fun handReturnsAndContinuesFromPointer() {
        val rig = Rig()
        repeat(5) { rig.frame(hand(0.5f, 0.55f, 0.25f)) }
        val before = rig.ptr.x to rig.ptr.y
        rig.frame(null)
        // Hand comes back somewhere else in the frame: pointer must not jump.
        val after = rig.frame(hand(0.2f, 0.3f, 0.25f))!!
        assertEquals(before.first, after.first, 0.01f)
        assertEquals(before.second, after.second, 0.01f)
    }

    @Test
    fun pinchDragReportsTravelAndKeepsPointerLocked() {
        val rig = Rig()
        var before = 0f to 0f
        repeat(20) { before = rig.frame(hand(0.5f, 0.6f, 0.25f))!! }
        for (i in 1..8) rig.frame(hand(0.5f, 0.6f, 0.25f, i / 8f))
        // Pinched hand moves up by 20% of the frame, then opens.
        for (i in 1..5) {
            val p = rig.frame(hand(0.5f, 0.6f - 0.04f * i, 0.25f, 1f))!!
            assertEquals(before.first, p.first, 0.5f)
            assertEquals(before.second, p.second, 0.5f)
        }
        for (i in 7 downTo 0) rig.frame(hand(0.5f, 0.4f, 0.25f, i / 8f))

        val start = rig.events.filterIsInstance<GestureEvent.DragStart>().single()
        assertEquals(PinchKind.PRIMARY, start.kind)
        assertEquals(Axis.VERTICAL, start.axis)
        val travel = rig.events.filterIsInstance<GestureEvent.DragDelta>().last().totalNorm
        assertEquals(-0.2f, travel, 0.02f)
        assertEquals(1, rig.events.count { it is GestureEvent.DragEnd })
        assertEquals("a drag must not also tap", 0, rig.events.count { it is GestureEvent.Tap })
    }

    @Test
    fun losingTheHandMidDragEndsTheDragOnce() {
        val rig = Rig()
        repeat(20) { rig.frame(hand(0.5f, 0.6f, 0.25f)) }
        for (i in 1..8) rig.frame(hand(0.5f, 0.6f, 0.25f, i / 8f))
        for (i in 1..4) rig.frame(hand(0.5f, 0.6f - 0.04f * i, 0.25f, 1f))
        assertEquals(1, rig.events.count { it is GestureEvent.DragStart })
        repeat(3) { rig.frame(null) }
        assertEquals(1, rig.events.count { it is GestureEvent.DragEnd })
    }

    @Test
    fun fingerFlickFiresWhileKnuckleIsStill() {
        val rig = Rig()
        // Index tip at bend k (0 = bent, 1 = straight); every other landmark is still.
        fun bent(k: Float) = hand(0.5f, 0.6f, 0.4f).toMutableList().also {
            it[8] = NormalizedLandmark.create(it[8].x(), it[8].y() + (1f - k) * 0.17f, 0f)
        }
        repeat(10) { rig.frame(bent(0f)) }
        for (k in listOf(0.5f, 1f, 1f)) rig.frame(bent(k))
        assertEquals(listOf(GestureEvent.Flick(FlickDirection.UP)), rig.events)
    }

    @Test
    fun screenRotationKeepsRelativePosition() {
        val p = PointerController(1080, 2400)
        p.setScreenSize(2400, 1080)
        assertEquals(1200f, p.x, 0.01f)
        assertEquals(540f, p.y, 0.01f)
    }
}
