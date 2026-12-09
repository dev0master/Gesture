"""Behavioral tests for the desktop pointer: steady clicks, distance
invariance, jitter rejection. Uses a synthetic 21-point hand.

Run from desktop/:  python -m unittest discover -s tests
"""

import math
import os
import random
import sys
import unittest
from types import SimpleNamespace as P

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from imaa.gesture_detector import GestureDetector, LongPress, Tap  # noqa: E402
from imaa.pointer import PointerController  # noqa: E402

ASPECT = 640 / 480
SCREEN = (1920, 1080)
FRAME_MS = 33.0

# Canonical right hand, palm facing the camera, index pointing up.
# Units: palm lengths (wrist -> middle knuckle = 1). y grows downward.
OPEN = {
    0: (0.0, 0.5),
    1: (-0.35, 0.30), 2: (-0.55, 0.05), 3: (-0.65, -0.15), 4: (-0.75, -0.35),   # thumb
    5: (-0.30, -0.45), 6: (-0.32, -0.80), 7: (-0.34, -1.10), 8: (-0.35, -1.35),  # index
    9: (0.0, -0.50), 10: (0.0, -0.60), 11: (0.0, -0.45), 12: (0.0, -0.40),      # middle (curled)
    13: (0.25, -0.45), 14: (0.25, -0.55), 15: (0.25, -0.42), 16: (0.25, -0.35),  # ring (curled)
    17: (0.45, -0.35), 18: (0.45, -0.42), 19: (0.43, -0.32), 20: (0.42, -0.25),  # pinky (curled)
}
PINCH_INDEX_TIP = (-0.60, -0.75)
PINCH_THUMB_TIP = (-0.62, -0.72)


def lerp(a, b, k):
    return (a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k)


def hand(cx, cy, scale, pinch=0.0, noise_px=0.0, rng=None):
    """Hand centered at (cx, cy) in normalized image coords, ``scale`` = palm
    length as a fraction of image height, ``pinch`` 0 (open) .. 1 (touching)."""
    pts = dict(OPEN)
    pts[8] = lerp(OPEN[8], PINCH_INDEX_TIP, pinch)
    pts[7] = lerp(OPEN[7], (-0.50, -0.85), pinch)
    pts[4] = lerp(OPEN[4], PINCH_THUMB_TIP, pinch)
    out = []
    for i in range(21):
        ox, oy = pts[i]
        x = cx + ox * scale / ASPECT
        y = cy + oy * scale
        if noise_px and rng:
            x += rng.gauss(0, noise_px / 640)
            y += rng.gauss(0, noise_px / 480)
        out.append(P(x=x, y=y))
    return out


class Rig:
    """Detector + pointer wired like the desktop Engine."""

    def __init__(self, speed=1.0):
        self.det = GestureDetector(pointer_landmark=5, stability_relative=0.25)
        self.ptr = PointerController(*SCREEN, speed)
        self.t = 1000.0
        self.events = []

    def frame(self, lm):
        self.t += FRAME_MS
        r = self.det.process(lm, self.t)
        if r.event is not None:
            self.events.append(r.event)
        if lm is None:
            self.ptr.hand_lost()
            return None
        return self.ptr.update(lm, ASPECT, r.cursor.pressed, self.t, (960.0, 540.0))


class PointerTests(unittest.TestCase):
    def _click_drift(self, scale, noise_px, seed=1):
        rng = random.Random(seed)
        rig = Rig()
        for _ in range(20):                       # steady, open
            before = rig.frame(hand(0.5, 0.55, scale, 0.0, noise_px, rng))
        positions = []
        for i in range(1, 9):                     # fingers close over ~0.26 s
            positions.append(rig.frame(hand(0.5, 0.55, scale, i / 8, noise_px, rng)))
        for _ in range(4):                        # brief hold
            positions.append(rig.frame(hand(0.5, 0.55, scale, 1.0, noise_px, rng)))
        for i in range(7, -1, -1):                # fingers open again
            positions.append(rig.frame(hand(0.5, 0.55, scale, i / 8, noise_px, rng)))
        drift = max(math.hypot(x - before[0], y - before[1]) for x, y in positions)
        return rig, drift

    def test_click_does_not_move_pointer_close_and_far(self):
        for scale in (0.40, 0.25, 0.12):          # very close, normal, far
            rig, drift = self._click_drift(scale, noise_px=0.8)
            with self.subTest(scale=scale):
                self.assertEqual(sum(isinstance(e, Tap) for e in rig.events), 1, rig.events)
                self.assertLess(drift, 2.0, f"pointer moved {drift:.1f}px while clicking")

    def test_long_press_is_still_steady(self):
        rng = random.Random(3)
        rig = Rig()
        for _ in range(20):
            before = rig.frame(hand(0.5, 0.55, 0.3, 0.0, 0.8, rng))
        pts = [rig.frame(hand(0.5, 0.55, 0.3, min(1.0, i / 8), 0.8, rng)) for i in range(1, 40)]
        self.assertTrue(any(isinstance(e, LongPress) for e in rig.events))
        self.assertLess(max(math.hypot(x - before[0], y - before[1]) for x, y in pts), 2.0)

    def _sweep(self, scale, palms=0.3, seconds=0.6, speed=1.0):
        rig = Rig(speed)
        for _ in range(15):
            start = rig.frame(hand(0.5, 0.55, scale))
        n = int(seconds * 1000 / FRAME_MS)
        for i in range(1, n + 1):
            dx = palms * scale / ASPECT * i / n
            end = rig.frame(hand(0.5 - dx, 0.55, scale))   # hand moves to the user's right
        for _ in range(10):
            end = rig.frame(hand(0.5 - palms * scale / ASPECT, 0.55, scale))
        return end[0] - start[0]

    def test_same_motion_same_distance_near_or_far(self):
        # A ~6 cm move. (On tiny moves a far hand loses a little more to the
        # pixel floor of the dead band; that is a fixed offset, not a scale.)
        near = self._sweep(0.35, palms=0.6)
        far = self._sweep(0.12, palms=0.6)
        self.assertGreater(near, 300, "hand motion should move the pointer")
        self.assertAlmostEqual(far / near, 1.0, delta=0.1)

    def test_resting_hand_does_not_jitter(self):
        # 2 px of landmark noise on a far (small) hand is a harsh case.
        for scale in (0.30, 0.10):
            rng = random.Random(7)
            rig = Rig()
            pts = [rig.frame(hand(0.5, 0.55, scale, 0.0, noise_px=2.0, rng=rng)) for _ in range(150)]
            xs = [p[0] for p in pts[10:]]
            ys = [p[1] for p in pts[10:]]
            with self.subTest(scale=scale):
                self.assertLess(max(xs) - min(xs), 4.0)
                self.assertLess(max(ys) - min(ys), 4.0)

    def test_speed_setting_scales_motion(self):
        base = self._sweep(0.25)
        fast = self._sweep(0.25, speed=2.0)
        self.assertLess(fast + 960, SCREEN[0], "sweep must not hit the screen edge")
        self.assertAlmostEqual(fast / base, 2.0, delta=0.1)

    def test_hand_reappears_from_current_pointer(self):
        rig = Rig()
        for _ in range(5):
            rig.frame(hand(0.5, 0.55, 0.25))
        rig.frame(None)
        # User moved the real mouse while the hand was away: resume from there.
        rig.t += FRAME_MS
        r = rig.det.process(hand(0.2, 0.3, 0.25), rig.t)
        pos = rig.ptr.update(hand(0.2, 0.3, 0.25), ASPECT, r.cursor.pressed, rig.t, (100.0, 200.0))
        self.assertEqual(pos, (100.0, 200.0))


if __name__ == "__main__":
    unittest.main()
