"""Stateful hand-gesture recognizer.

A line-for-line port of the Android app's GestureDetector.kt so both
platforms behave the same: same poses, thresholds and timings.

Each call to :meth:`GestureDetector.process` returns a :class:`Result` with:
  - ``cursor``: cursor position (normalized 0..1 image coords) + pressed flag,
    or ``None`` when no hand is in view.
  - ``event``: a discrete gesture event when a transition fired, else ``None``.

Cursor anchoring: when the user starts to pinch, the index fingertip curls
toward the thumb and drags the raw landmark away from the target. We keep a
short rolling buffer of fingertip samples and "rewind" to the latest sample
where the hand was clearly open; that anchor is used for the visible cursor
and for the click itself.

Pinch state machine:
  Idle --pinch--> Pressing --release before LONG_PRESS--> (Tap) Idle
  Pressing --held >= LONG_PRESS--> (LongPress) Consumed --release--> Idle
"""

from __future__ import annotations

import math
import time
from collections import deque
from dataclasses import dataclass
from enum import Enum
from typing import Optional, Sequence

# ---- Tunables (identical to the Android app) ----
PINCH_RATIO_THRESHOLD = 0.28
PINCH_OPEN_RATIO = 0.50
TIP_BUFFER_MS = 500
STABILITY_WINDOW_MS = 250
STABILITY_THRESHOLD = 0.04
MIN_STABILITY_SAMPLES = 3
INDEX_GATE_RATIO = 1.1
MIN_TAP_HOLD_MS = 80
LONG_PRESS_THRESHOLD_MS = 600
REARM_COOLDOWN_MS = 400
EXTEND_RATIO = 1.4
CURL_RATIO = 1.2
ROCKER_DEBOUNCE_MS = 120
ROCKER_TIMEOUT_MS = 800
BACK_HOLD_MS = 1000
BACK_COOLDOWN_MS = 1500


def now_ms() -> float:
    return time.monotonic() * 1000.0


class RockerState(Enum):
    INACTIVE = 0
    NEUTRAL = 1
    SCROLL_UP = 2
    SCROLL_DOWN = 3


class Direction(Enum):
    UP = "up"
    DOWN = "down"


@dataclass(frozen=True)
class Tap:
    x: float
    y: float


@dataclass(frozen=True)
class LongPress:
    x: float
    y: float


@dataclass(frozen=True)
class ScrollStart:
    direction: Direction


@dataclass(frozen=True)
class ScrollStop:
    pass


@dataclass(frozen=True)
class Back:
    pass


@dataclass(frozen=True)
class CursorState:
    x: float
    y: float
    pressed: bool


@dataclass(frozen=True)
class Result:
    cursor: Optional[CursorState]
    event: object  # one of the event dataclasses above, or None


@dataclass
class _TipSample:
    t: float
    x: float
    y: float
    pinch_ratio: float


class _Press(Enum):
    IDLE = 0
    PRESSING = 1
    CONSUMED = 2


def _dist(a, b) -> float:
    return math.hypot(a.x - b.x, a.y - b.y)


class GestureDetector:
    def __init__(self, pointer_landmark: int = 8,
                 stability_relative: Optional[float] = None) -> None:
        """``pointer_landmark``: point whose stillness gates a click (8 = index
        tip, as on Android; the desktop uses 5, the index knuckle, which stays
        still while pinching). ``stability_relative``: if set, the stillness
        threshold is this fraction of hand size instead of a fixed
        STABILITY_THRESHOLD, so it behaves the same near and far.
        """
        self._pointer = pointer_landmark
        self._stability_relative = stability_relative
        self._press = _Press.IDLE
        self._press_started = 0.0
        self._pressed_x = 0.0
        self._pressed_y = 0.0
        self._last_press_ended = 0.0

        self._tips: deque[_TipSample] = deque()

        self.rocker_state = RockerState.INACTIVE
        self._rocker_last_pose_seen = 0.0
        self._rocker_candidate: Optional[RockerState] = None
        self._rocker_candidate_since = 0.0

        self._back_held_since: Optional[float] = None
        self._last_back = 0.0

    # ------------------------------------------------------------------
    def process(self, lm: Sequence, now: Optional[float] = None) -> Result:
        if now is None:
            now = now_ms()

        if lm is None or len(lm) < 21:
            event = None
            if (self.rocker_state != RockerState.INACTIVE
                    and now - self._rocker_last_pose_seen > ROCKER_TIMEOUT_MS):
                was_scrolling = self.rocker_state in (RockerState.SCROLL_UP, RockerState.SCROLL_DOWN)
                self.rocker_state = RockerState.INACTIVE
                if was_scrolling:
                    event = ScrollStop()
            self._reset_transient()
            return Result(None, event)

        wrist = lm[0]
        hand_size = max(_dist(wrist, lm[9]), 0.001)
        index_tip, thumb_tip = lm[8], lm[4]
        fx, fy = lm[self._pointer].x, lm[self._pointer].y
        stability = (self._stability_relative * hand_size
                     if self._stability_relative is not None else STABILITY_THRESHOLD)

        pinch_ratio = _dist(thumb_tip, index_tip) / hand_size
        is_pinching = pinch_ratio < PINCH_RATIO_THRESHOLD
        hand_closing = pinch_ratio < PINCH_OPEN_RATIO

        self._tips.append(_TipSample(now, fx, fy, pinch_ratio))
        while self._tips and now - self._tips[0].t > TIP_BUFFER_MS:
            self._tips.popleft()

        last_open = next((s for s in reversed(self._tips) if s.pinch_ratio > PINCH_OPEN_RATIO), None)
        anchor_x = last_open.x if last_open else fx
        anchor_y = last_open.y if last_open else fy

        event = None
        pressed = False
        cx, cy = fx, fy

        # ---------- Press state machine (Tap / LongPress) ----------
        if self._press == _Press.IDLE:
            if hand_closing:
                cx, cy = anchor_x, anchor_y
            if (is_pinching
                    and self._is_cursor_stable(now, stability)
                    and _dist(lm[8], wrist) > _dist(lm[5], wrist) * INDEX_GATE_RATIO
                    and now - self._last_press_ended > REARM_COOLDOWN_MS):
                self._press = _Press.PRESSING
                self._press_started = now
                self._pressed_x, self._pressed_y = anchor_x, anchor_y
                pressed = True
                cx, cy = anchor_x, anchor_y
        elif self._press == _Press.PRESSING:
            pressed = True
            cx, cy = self._pressed_x, self._pressed_y
            held = now - self._press_started
            if not is_pinching:
                if held >= MIN_TAP_HOLD_MS:
                    event = Tap(self._pressed_x, self._pressed_y)
                self._press = _Press.IDLE
                self._last_press_ended = now
                pressed = False
                cx, cy = fx, fy
            elif held >= LONG_PRESS_THRESHOLD_MS:
                event = LongPress(self._pressed_x, self._pressed_y)
                self._press = _Press.CONSUMED
        else:  # CONSUMED
            pressed = is_pinching
            cx, cy = self._pressed_x, self._pressed_y
            if not is_pinching:
                self._press = _Press.IDLE
                self._last_press_ended = now
                pressed = False
                cx, cy = fx, fy

        press_idle = self._press == _Press.IDLE and not pressed

        # ---------- Rocker (continuous scroll) ----------
        if event is None and press_idle:
            event = self._update_rocker(lm, now)

        # ---------- Pinky-only held -> Back ----------
        if event is None and press_idle:
            if self._is_pinky_only(lm):
                if self._back_held_since is None:
                    self._back_held_since = now
                elif (now - self._back_held_since >= BACK_HOLD_MS
                      and now - self._last_back > BACK_COOLDOWN_MS):
                    self._back_held_since = None
                    self._last_back = now
                    event = Back()
            else:
                self._back_held_since = None
        else:
            self._back_held_since = None

        return Result(CursorState(cx, cy, pressed), event)

    # ------------------------------------------------------------------
    def _is_cursor_stable(self, now: float, threshold: float = STABILITY_THRESHOLD) -> bool:
        xs, ys = [], []
        for s in self._tips:
            if now - s.t > STABILITY_WINDOW_MS:
                continue
            xs.append(s.x)
            ys.append(s.y)
        if len(xs) < MIN_STABILITY_SAMPLES:
            return False
        return (max(xs) - min(xs)) < threshold and (max(ys) - min(ys)) < threshold

    @staticmethod
    def _extended(lm, tip: int, mcp: int) -> bool:
        return _dist(lm[tip], lm[0]) > _dist(lm[mcp], lm[0]) * EXTEND_RATIO

    @staticmethod
    def _curled(lm, tip: int, mcp: int) -> bool:
        return _dist(lm[tip], lm[0]) < _dist(lm[mcp], lm[0]) * CURL_RATIO

    def _is_closed_fist(self, lm) -> bool:
        return all(self._curled(lm, t, m) for t, m in ((8, 5), (12, 9), (16, 13), (20, 17)))

    def _is_victory(self, lm) -> bool:
        return (self._extended(lm, 8, 5) and self._extended(lm, 12, 9)
                and self._curled(lm, 16, 13) and self._curled(lm, 20, 17))

    def _is_pointing(self, lm) -> bool:
        return (self._extended(lm, 8, 5) and self._curled(lm, 12, 9)
                and self._curled(lm, 16, 13) and self._curled(lm, 20, 17))

    def _is_pinky_only(self, lm) -> bool:
        return (self._curled(lm, 8, 5) and self._curled(lm, 12, 9)
                and self._curled(lm, 16, 13) and self._extended(lm, 20, 17))

    def _update_rocker(self, lm, now: float):
        active = self.rocker_state != RockerState.INACTIVE
        if self._is_victory(lm):
            target = RockerState.NEUTRAL
        elif active and self._is_pointing(lm):
            target = RockerState.SCROLL_UP
        elif active and self._is_closed_fist(lm):
            target = RockerState.SCROLL_DOWN
        else:
            target = None

        if target is not None:
            self._rocker_last_pose_seen = now

        if target != self._rocker_candidate:
            self._rocker_candidate = target
            self._rocker_candidate_since = now

        previous = self.rocker_state
        if (target is not None and target != self.rocker_state
                and now - self._rocker_candidate_since >= ROCKER_DEBOUNCE_MS):
            self.rocker_state = target
        elif (target is None and self.rocker_state != RockerState.INACTIVE
              and now - self._rocker_last_pose_seen > ROCKER_TIMEOUT_MS):
            self.rocker_state = RockerState.INACTIVE

        if previous == self.rocker_state:
            return None
        if self.rocker_state == RockerState.SCROLL_UP:
            return ScrollStart(Direction.UP)
        if self.rocker_state == RockerState.SCROLL_DOWN:
            return ScrollStart(Direction.DOWN)
        if previous in (RockerState.SCROLL_UP, RockerState.SCROLL_DOWN):
            return ScrollStop()
        return None

    def _reset_transient(self) -> None:
        self._back_held_since = None
        self._tips.clear()
        self._rocker_candidate = None
