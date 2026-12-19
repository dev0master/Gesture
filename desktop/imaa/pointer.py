"""Hand-to-pointer mapping for the desktop app.

Turns hand landmarks into a smooth, steady mouse-pointer target:

* Tracks the index finger's **base knuckle** (landmark 5), not its tip. The
  tip travels when you pinch to click; the knuckle barely moves, so clicking
  no longer drags the pointer.
* **Relative motion scaled by hand size.** Movement is measured in "palm
  lengths", so the same physical motion moves the pointer the same distance
  whether the hand is close to the camera or far from it. Like a mouse, the
  pointer stays put when the hand leaves the frame and resumes from there.
* **One Euro filter + dead band** remove landmark jitter while resting,
  without adding lag to deliberate fast moves.
* **Click lock:** the pointer freezes as the fingers start to close, rewinds
  to where it was before the pinch began, and stays frozen briefly after
  release so opening the fingers doesn't nudge it either.
* **Flick undo:** a flick is a scroll, not a pointer move, so the pointer goes
  back to where it was before the flick and stays there while the hand returns.

Pure logic with no Win32 calls, so it can be unit-tested.
"""

from __future__ import annotations

import math
from collections import deque
from typing import Optional, Sequence

# Landmark indices (MediaPipe hand model).
WRIST, THUMB_TIP, INDEX_MCP, INDEX_TIP, MIDDLE_MCP, PINKY_MCP = 0, 4, 5, 8, 9, 17

# Freeze the pointer once thumb–index distance drops below this fraction of
# hand size (the click itself fires at 0.28, see gesture_detector).
FREEZE_RATIO = 0.40
# Where to rewind to on a click: the last moment the hand was clearly open.
OPEN_RATIO = 0.50
REWIND_WINDOW_MS = 500
# Keep the pointer frozen this long after the pinch is released.
RELEASE_HOLD_MS = 250
# On a flick: how far back to rewind, then ignore the hand until it is back
# within FLICK_NEAR palm lengths of where it started (plus a moment to settle),
# or until FLICK_MAX_HOLD_MS if it stays elsewhere.
FLICK_REWIND_MS = 350
FLICK_NEAR = 0.3
FLICK_SETTLE_MS = 200
FLICK_MAX_HOLD_MS = 1000

# Jitter control. The dead band is a fraction of palm length, but never less
# than DEAD_BAND_MIN (image-height units, ~4 px at 480p): landmark noise is
# a roughly fixed number of camera pixels, so small (far) hands need the floor.
DEAD_BAND = 0.02
DEAD_BAND_MIN = 4.0 / 480
FILTER_MIN_CUTOFF = 1.0   # Hz: smoothing strength at rest
FILTER_BETA = 0.8         # how fast smoothing relaxes as speed (palm/s) grows
FILTER_D_CUTOFF = 1.0

# Pixels per palm length at speed setting 1.0, as a fraction of screen width.
BASE_GAIN = 1 / 1.8
# Pointer acceleration: factor = clamp(ACCEL_MIN + ACCEL_SLOPE * speed).
# Slow moves get a low gain (precision, and residual noise stays small);
# fast sweeps up to 2.2x so the whole screen is reachable.
ACCEL_MIN, ACCEL_SLOPE, ACCEL_MAX = 0.4, 0.5, 2.2

SIZE_SMOOTHING = 0.15     # EMA weight for the hand-size estimate


class OneEuroFilter:
    """One Euro filter (Casiez et al. 2012). ``scale`` normalizes the speed
    term so ``beta`` is expressed in palm lengths per second."""

    def __init__(self, min_cutoff: float, beta: float, d_cutoff: float) -> None:
        self.min_cutoff, self.beta, self.d_cutoff = min_cutoff, beta, d_cutoff
        self._x: Optional[float] = None
        self._dx = 0.0
        self._t: Optional[float] = None

    @staticmethod
    def _alpha(cutoff: float, dt: float) -> float:
        tau = 1.0 / (2 * math.pi * cutoff)
        return 1.0 / (1.0 + tau / dt)

    def reset(self) -> None:
        self._x, self._t, self._dx = None, None, 0.0

    def __call__(self, x: float, t_s: float, scale: float = 1.0) -> float:
        if self._x is None or self._t is None:
            self._x, self._t = x, t_s
            return x
        dt = max(t_s - self._t, 1e-3)
        dx = (x - self._x) / dt
        a_d = self._alpha(self.d_cutoff, dt)
        self._dx = a_d * dx + (1 - a_d) * self._dx
        cutoff = self.min_cutoff + self.beta * abs(self._dx) / max(scale, 1e-6)
        a = self._alpha(cutoff, dt)
        self._x = a * x + (1 - a) * self._x
        self._t = t_s
        return self._x


def _dist(a, b, aspect: float) -> float:
    return math.hypot((a.x - b.x) * aspect, a.y - b.y)


def hand_size(lm: Sequence, aspect: float) -> float:
    """Palm length in image-height units, robust to the hand turning sideways."""
    length = _dist(lm[WRIST], lm[MIDDLE_MCP], aspect)
    width = _dist(lm[INDEX_MCP], lm[PINKY_MCP], aspect) * 1.25
    return max(length, width, 1e-4)


def pinch_ratio(lm: Sequence, aspect: float) -> float:
    """Same measure as the gesture detector (thumb–index tip / wrist–middle MCP)."""
    return _dist(lm[THUMB_TIP], lm[INDEX_TIP], 1.0) / max(_dist(lm[WRIST], lm[MIDDLE_MCP], 1.0), 1e-3)


class PointerController:
    def __init__(self, screen_w: int, screen_h: int, speed: float = 1.0) -> None:
        self.screen_w, self.screen_h = screen_w, screen_h
        self.speed = speed
        self.target: Optional[tuple[float, float]] = None
        self._fx = OneEuroFilter(FILTER_MIN_CUTOFF, FILTER_BETA, FILTER_D_CUTOFF)
        self._fy = OneEuroFilter(FILTER_MIN_CUTOFF, FILTER_BETA, FILTER_D_CUTOFF)
        self._size: Optional[float] = None
        self._anchor: Optional[tuple[float, float]] = None  # dead-band anchor, image units
        self._prev_t: Optional[float] = None
        self._was_pressed = False
        self._released_at = -1e9
        self._hold_until = -1e9
        self._flick_origin: Optional[tuple[float, float]] = None  # hand position, image units
        # t, pointer x, pointer y, pinch ratio, hand position
        self._history: deque[tuple[float, float, float, float, tuple[float, float]]] = deque()
        self.frozen = False

    # ------------------------------------------------------------------
    def hand_lost(self) -> None:
        """Hand left the frame: forget motion state. The pointer stays where it
        is; when the hand returns, motion resumes from the pointer's actual
        position (which the user may have moved with the real mouse)."""
        self.target = None
        self._fx.reset()
        self._fy.reset()
        self._size = None
        self._anchor = None
        self._prev_t = None
        self._history.clear()
        self._was_pressed = False
        self._flick_origin = None
        self._hold_until = -1e9

    def update(self, lm: Sequence, aspect: float, pressed: bool, now_ms: float,
               current: tuple[float, float]) -> tuple[float, float]:
        """Feed one frame; returns the pointer target in screen pixels.

        ``current`` is the real pointer position, used when the hand reappears
        so motion continues from wherever the pointer is.
        """
        t = now_ms / 1000.0
        size_raw = hand_size(lm, aspect)
        self._size = size_raw if self._size is None else (
            self._size + SIZE_SMOOTHING * (size_raw - self._size))
        size = self._size

        # Mirror X: the webcam image is not mirrored, the user's view is.
        px = (1.0 - lm[INDEX_MCP].x) * aspect
        py = lm[INDEX_MCP].y
        fx = self._fx(px, t, size)
        fy = self._fy(py, t, size)

        if self.target is None or self._anchor is None or self._prev_t is None:
            if self.target is None:
                self.target = (float(current[0]), float(current[1]))
            self._anchor = (fx, fy)
            self._prev_t = t
            self._record(now_ms, pinch_ratio(lm, aspect), (fx, fy))
            return self.target

        # Dead band (image units, radius proportional to hand size): the anchor
        # only moves when the point pulls it beyond the band. Only the anchor's
        # *movement* is divided by hand size, so a noisy size estimate never
        # creates motion by itself.
        ax, ay = self._anchor
        dx, dy = fx - ax, fy - ay
        dist = math.hypot(dx, dy)
        band = max(DEAD_BAND * size, DEAD_BAND_MIN)
        move_x = move_y = 0.0
        if dist > band:
            k = (dist - band) / dist
            self._anchor = (ax + dx * k, ay + dy * k)
            move_x, move_y = dx * k / size, dy * k / size  # palm lengths

        dt = max(t - self._prev_t, 1e-3)
        self._prev_t = t
        speed = math.hypot(move_x, move_y) / dt  # palm lengths per second

        ratio = pinch_ratio(lm, aspect)
        if pressed and not self._was_pressed:
            self._rewind(now_ms)
        if self._was_pressed and not pressed:
            self._released_at = now_ms
        self._was_pressed = pressed

        if self._flick_origin is not None:
            ox, oy = self._flick_origin
            if now_ms >= self._hold_until:
                self._flick_origin = None
            elif math.hypot(px - ox, py - oy) < FLICK_NEAR * size:
                self._flick_origin = None
                self._hold_until = min(self._hold_until, now_ms + FLICK_SETTLE_MS)

        self.frozen = (pressed or ratio < FREEZE_RATIO
                       or now_ms - self._released_at < RELEASE_HOLD_MS
                       or now_ms < self._hold_until)
        if not self.frozen and (move_x or move_y):
            accel = min(max(ACCEL_MIN + ACCEL_SLOPE * speed, ACCEL_MIN), ACCEL_MAX)
            gain = self.screen_w * BASE_GAIN * self.speed * accel
            x = min(max(self.target[0] + move_x * gain, 0.0), self.screen_w - 1.0)
            y = min(max(self.target[1] + move_y * gain, 0.0), self.screen_h - 1.0)
            self.target = (x, y)

        self._record(now_ms, ratio, (fx, fy))
        return self.target

    def undo_flick(self, now_ms: float) -> Optional[tuple[float, float]]:
        """The motion just seen was a flick: take it back. Returns the target."""
        for t, x, y, _ratio, hand in self._history:
            if now_ms - t <= FLICK_REWIND_MS:
                self.target = (x, y)
                self._flick_origin = hand
                break
        self._hold_until = now_ms + FLICK_MAX_HOLD_MS
        return self.target

    # ------------------------------------------------------------------
    def _record(self, now_ms: float, ratio: float, hand: tuple[float, float]) -> None:
        assert self.target is not None
        self._history.append((now_ms, self.target[0], self.target[1], ratio, hand))
        while self._history and now_ms - self._history[0][0] > REWIND_WINDOW_MS:
            self._history.popleft()

    def _rewind(self, now_ms: float) -> None:
        """On pinch start, go back to where the pointer was while the hand was open."""
        for t, x, y, ratio, _hand in reversed(self._history):
            if ratio > OPEN_RATIO and now_ms - t <= REWIND_WINDOW_MS:
                self.target = (x, y)
                return
