"""Stateful hand-gesture recognizer.

Same gestures as the Android app's GestureDetector.kt: two pinch kinds
(thumb+index = PRIMARY, thumb+middle = SECONDARY) that can be tapped, held or
dragged, quick flicks, and the pinky-only Back pose. On top of those the
desktop keeps its continuous scroll mode ("rocker": victory, then point/fist).

Each call to :meth:`GestureDetector.process` returns a :class:`Result` with the
cursor state (``None`` when no hand is in view) and at most one event.

Pinch state machine, one per kind (only one kind can be engaged at a time):
  Idle --pinch--> Pressing --quick release--> (Tap / SecondaryTap) Idle
  Pressing --held >= LONG_PRESS--> (LongPress, primary only) Consumed --> Idle
  Pressing --moved past the drag threshold--> (DragStart) Dragging
  Dragging --moved--> (DragDelta)     Dragging --release--> (DragEnd) Idle

Deliberate differences from Android, where distances are fractions of the
camera image:
  * Drag and flick distances are in **palm lengths**, corrected for the image's
    aspect ratio, so they feel the same near the webcam and far from it.
  * An ambiguous three-finger pinch counts as PRIMARY (a click).
  * Once engaged, a pinch lasts until its own two fingers open.
"""

from __future__ import annotations

import math
import time
from collections import deque
from dataclasses import dataclass
from enum import Enum
from typing import Optional, Sequence

from .pointer import hand_size as palm_length

# ---- Pinch (same as Android) ----
PINCH_RATIO_THRESHOLD = 0.28
PINCH_MARGIN = 0.06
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

# ---- Drag (palm lengths) ----
DEFAULT_DRAG_ACTIVATION = 0.35
DIRECTION_LOCK_MARGIN = 0.08
DRAG_QUANTUM = 0.05
# A drag ends only when the fingers clearly open, so jitter can't cut it short.
DRAG_RELEASE_RATIO = 0.38

# ---- Flick (palm lengths) ----
FLICK_WINDOW_MS = 250
FLICK_MIN_DISPLACEMENT = 0.8
FLICK_MIN_VELOCITY = 4.0          # palm lengths per second, peak
FLICK_COOLDOWN_MS = 600
FLICK_DIRECTION_RATIO = 1.5

# ---- Back ----
BACK_HOLD_MS = 800
BACK_COOLDOWN_MS = 1500

# ---- Continuous scroll mode (desktop only) ----
# Entering needs a still victory sign for a moment: a moving one is a flick.
ROCKER_ENTER_MS = 300
ROCKER_DEBOUNCE_MS = 120
ROCKER_TIMEOUT_MS = 800


def now_ms() -> float:
    return time.monotonic() * 1000.0


class RockerState(Enum):
    INACTIVE = 0
    NEUTRAL = 1
    SCROLL_UP = 2
    SCROLL_DOWN = 3


class Direction(Enum):
    """Which way the content moves, like a finger swiping a touch screen."""
    UP = "up"
    DOWN = "down"
    LEFT = "left"
    RIGHT = "right"


class PinchKind(Enum):
    PRIMARY = "primary"        # thumb + index
    SECONDARY = "secondary"    # thumb + middle


class Axis(Enum):
    HORIZONTAL = "horizontal"
    VERTICAL = "vertical"


@dataclass(frozen=True)
class Tap:
    x: float
    y: float


@dataclass(frozen=True)
class LongPress:
    x: float
    y: float


@dataclass(frozen=True)
class SecondaryTap:
    pass


@dataclass(frozen=True)
class DragStart:
    """``total`` is the signed distance so far in palm lengths, as the user
    sees it: positive = their right, or down."""
    kind: PinchKind
    axis: Axis
    total: float


@dataclass(frozen=True)
class DragDelta:
    kind: PinchKind
    axis: Axis
    delta: float   # since the previous DragStart/DragDelta
    total: float   # since the pinch began


@dataclass(frozen=True)
class DragEnd:
    kind: PinchKind
    axis: Axis


@dataclass(frozen=True)
class Flick:
    direction: Direction   # UP (pointing) or DOWN (victory)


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
    open_ratio: float


@dataclass
class _FlickSample:
    t: float
    x: float
    y: float
    palm: float


class _Phase(Enum):
    IDLE = 0
    PRESSING = 1
    DRAGGING = 2
    CONSUMED = 3


class _Kind:
    def __init__(self, kind: PinchKind) -> None:
        self.kind = kind
        self.phase = _Phase.IDLE
        self.started = 0.0
        self.ended = -1e9
        self.x = self.y = 0.0     # where the pinch began, normalized image coords
        self.palm = 1.0           # palm length when it began
        self.axis = Axis.VERTICAL
        self.sent = 0.0

    def release(self, now: float) -> None:
        self.phase = _Phase.IDLE
        self.ended = now


def _dist(a, b) -> float:
    return math.hypot(a.x - b.x, a.y - b.y)


class GestureDetector:
    def __init__(self, pointer_landmark: int = 8, stability_relative: Optional[float] = None,
                 aspect: float = 4 / 3) -> None:
        """``pointer_landmark``: point whose stillness gates a click and whose
        travel drives drags (the app uses 5, the index knuckle, which stays
        still while pinching). ``stability_relative``: if set, the stillness
        threshold is this fraction of hand size instead of a fixed
        STABILITY_THRESHOLD. ``aspect``: camera image width / height.
        """
        self._pointer = pointer_landmark
        self._stability_relative = stability_relative
        self.aspect = aspect

        # Live settings. Gestures with nothing assigned are switched off, so
        # they can't hold the pointer or swallow a click.
        self.drag_activation = DEFAULT_DRAG_ACTIVATION
        self.drag_kinds = frozenset(PinchKind)
        self.secondary_enabled = True
        self.flick_up_enabled = True
        self.flick_down_enabled = True
        self.rocker_enabled = True

        self._primary = _Kind(PinchKind.PRIMARY)
        self._secondary = _Kind(PinchKind.SECONDARY)
        self._tips: deque[_TipSample] = deque()

        self._flick_history: deque[_FlickSample] = deque()
        self._flick_pose: Optional[Direction] = None
        self._last_flick = -1e9

        self.rocker_state = RockerState.INACTIVE
        self._rocker_last_pose_seen = 0.0
        self._rocker_candidate: Optional[RockerState] = None
        self._rocker_candidate_since = 0.0

        self._back_held_since: Optional[float] = None
        self._last_back = -1e9

    # ------------------------------------------------------------------
    def process(self, lm: Optional[Sequence], now: Optional[float] = None) -> Result:
        if now is None:
            now = now_ms()
        if lm is None or len(lm) < 21:
            return Result(None, self._hand_lost(now))

        size = max(_dist(lm[0], lm[9]), 0.001)
        fx, fy = lm[self._pointer].x, lm[self._pointer].y
        stability = (self._stability_relative * size
                     if self._stability_relative is not None else STABILITY_THRESHOLD)

        primary_ratio = _dist(lm[4], lm[8]) / size
        secondary_ratio = _dist(lm[4], lm[12]) / size

        self._tips.append(_TipSample(now, fx, fy, primary_ratio))
        while now - self._tips[0].t > TIP_BUFFER_MS:
            self._tips.popleft()

        was_idle = self._active() is None
        rearmed = now - max(self._primary.ended, self._secondary.ended) > REARM_COOLDOWN_MS
        event = None
        for state, ratio, pinching in (
            (self._primary, primary_ratio, self._primary_pinch(lm, primary_ratio, secondary_ratio)),
            (self._secondary, secondary_ratio, self._secondary_pinch(lm, primary_ratio, secondary_ratio)),
        ):
            if state.phase == _Phase.IDLE:
                if (pinching and rearmed and self._active() is None
                        and self._is_cursor_stable(now, stability)):
                    self._press(state, lm, fx, fy, now)
            else:
                event = self._update_press(state, ratio, fx, fy, now)

        active = self._active()
        if active is None:
            # One event per frame, in this order. (A just-released pinch may
            # already have produced one.)
            if event is None:
                event = self._update_flick(lm, now)
            if event is None:
                event = self._update_rocker(lm, now, stability)
            if event is None:
                event = self._update_back(lm, now)
            return Result(CursorState(fx, fy, False), event)

        # A pinch took over: drop everything the pose gestures were tracking.
        self._reset_flick()
        self._back_held_since = None
        if was_idle:
            event = self._leave_rocker()
        return Result(CursorState(active.x, active.y, True), event)

    # ---- Pinches -------------------------------------------------------
    def _active(self) -> Optional[_Kind]:
        for state in (self._primary, self._secondary):
            if state.phase != _Phase.IDLE:
                return state
        return None

    @staticmethod
    def _off_palm(lm, tip: int, mcp: int) -> bool:
        return _dist(lm[tip], lm[0]) > _dist(lm[mcp], lm[0]) * INDEX_GATE_RATIO

    def _secondary_pinch(self, lm, primary: float, secondary: float) -> bool:
        return (self.secondary_enabled and secondary < PINCH_RATIO_THRESHOLD
                and primary - secondary > PINCH_MARGIN
                and self._off_palm(lm, 8, 5) and self._off_palm(lm, 12, 9))

    def _primary_pinch(self, lm, primary: float, secondary: float) -> bool:
        return (primary < PINCH_RATIO_THRESHOLD and self._off_palm(lm, 8, 5)
                and not self._secondary_pinch(lm, primary, secondary))

    def _press(self, state: _Kind, lm, fx: float, fy: float, now: float) -> None:
        last_open = next((s for s in reversed(self._tips) if s.open_ratio > PINCH_OPEN_RATIO), None)
        state.phase = _Phase.PRESSING
        state.started = now
        state.x, state.y = (last_open.x, last_open.y) if last_open else (fx, fy)
        state.palm = palm_length(lm, self.aspect)

    def _update_press(self, state: _Kind, ratio: float, fx: float, fy: float, now: float):
        dragging = state.phase == _Phase.DRAGGING
        if ratio >= (DRAG_RELEASE_RATIO if dragging else PINCH_RATIO_THRESHOLD):
            phase, held = state.phase, now - state.started
            state.release(now)
            if phase == _Phase.DRAGGING:
                return DragEnd(state.kind, state.axis)
            if phase == _Phase.PRESSING and held >= MIN_TAP_HOLD_MS:
                return Tap(state.x, state.y) if state.kind == PinchKind.PRIMARY else SecondaryTap()
            return None

        # Distance since the pinch began. The camera image is not mirrored, so
        # flip X to get the user's own left and right.
        dx = (state.x - fx) * self.aspect / state.palm
        dy = (fy - state.y) / state.palm

        if state.phase == _Phase.PRESSING:
            if (state.kind in self.drag_kinds
                    and max(abs(dx), abs(dy)) >= self.drag_activation
                    and abs(abs(dx) - abs(dy)) >= DIRECTION_LOCK_MARGIN):
                state.phase = _Phase.DRAGGING
                state.axis = Axis.HORIZONTAL if abs(dx) > abs(dy) else Axis.VERTICAL
                state.sent = dx if state.axis == Axis.HORIZONTAL else dy
                return DragStart(state.kind, state.axis, state.sent)
            if state.kind == PinchKind.PRIMARY and now - state.started >= LONG_PRESS_THRESHOLD_MS:
                state.phase = _Phase.CONSUMED
                return LongPress(state.x, state.y)
        elif dragging:
            total = dx if state.axis == Axis.HORIZONTAL else dy
            delta = total - state.sent
            if abs(delta) >= DRAG_QUANTUM:
                state.sent = total
                return DragDelta(state.kind, state.axis, delta, total)
        return None

    def _hand_lost(self, now: float):
        """Release whatever was held. An unfinished press is dropped (no click),
        but a drag always gets its DragEnd so continuous actions stop."""
        event = None
        for state in (self._primary, self._secondary):
            if state.phase == _Phase.DRAGGING:
                event = DragEnd(state.kind, state.axis)
            if state.phase != _Phase.IDLE:
                state.release(now)
        if (event is None and self.rocker_state != RockerState.INACTIVE
                and now - self._rocker_last_pose_seen > ROCKER_TIMEOUT_MS):
            event = self._leave_rocker()
        self._tips.clear()
        self._reset_flick()
        self._back_held_since = None
        self._rocker_candidate = None
        return event

    def _is_cursor_stable(self, now: float, threshold: float) -> bool:
        recent = [s for s in self._tips if now - s.t <= STABILITY_WINDOW_MS]
        if len(recent) < MIN_STABILITY_SAMPLES:
            return False
        xs, ys = [s.x for s in recent], [s.y for s in recent]
        return max(xs) - min(xs) < threshold and max(ys) - min(ys) < threshold

    # ---- Poses ---------------------------------------------------------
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

    # ---- Flick ---------------------------------------------------------
    def _reset_flick(self) -> None:
        self._flick_history.clear()
        self._flick_pose = None

    def _update_flick(self, lm, now: float):
        """Pointing + fast upward motion -> UP; victory + fast downward -> DOWN."""
        if now - self._last_flick < FLICK_COOLDOWN_MS:
            return None
        pose = None
        if self.rocker_state == RockerState.INACTIVE and self.flick_up_enabled and self._is_pointing(lm):
            pose = Direction.UP
        elif (self.rocker_state in (RockerState.INACTIVE, RockerState.NEUTRAL)
              and self.flick_down_enabled and self._is_victory(lm)):
            pose = Direction.DOWN
        if pose != self._flick_pose:
            self._reset_flick()
            self._flick_pose = pose
        if pose is None:
            return None

        hist = self._flick_history
        hist.append(_FlickSample(now, lm[8].x * self.aspect, lm[8].y, palm_length(lm, self.aspect)))
        while now - hist[0].t > FLICK_WINDOW_MS:
            hist.popleft()
        if len(hist) < 3:
            return None

        palm = hist[0].palm
        dx = abs(hist[-1].x - hist[0].x) / palm
        dy = (hist[-1].y - hist[0].y) / palm
        along = -dy if pose == Direction.UP else dy
        if along < FLICK_MIN_DISPLACEMENT or along < FLICK_DIRECTION_RATIO * dx:
            return None
        samples = list(hist)
        peak = max(abs(b.y - a.y) / palm / (max(b.t - a.t, 1.0) / 1000.0)
                   for a, b in zip(samples, samples[1:]))
        if peak < FLICK_MIN_VELOCITY:
            return None

        self._last_flick = now
        self._reset_flick()
        # A flick is not the start of scroll mode: make the user settle again.
        self._leave_rocker()
        return Flick(pose)

    # ---- Back ----------------------------------------------------------
    def _update_back(self, lm, now: float):
        if not self._is_pinky_only(lm):
            self._back_held_since = None
        elif self._back_held_since is None:
            self._back_held_since = now
        elif now - self._back_held_since >= BACK_HOLD_MS and now - self._last_back > BACK_COOLDOWN_MS:
            self._back_held_since = None
            self._last_back = now
            return Back()
        return None

    # ---- Continuous scroll mode ------------------------------------------
    def _leave_rocker(self):
        was_scrolling = self.rocker_state in (RockerState.SCROLL_UP, RockerState.SCROLL_DOWN)
        self.rocker_state = RockerState.INACTIVE
        self._rocker_candidate = None
        return ScrollStop() if was_scrolling else None

    def _update_rocker(self, lm, now: float, stability: float):
        if not self.rocker_enabled:
            return self._leave_rocker()
        active = self.rocker_state != RockerState.INACTIVE
        target = None
        if self._is_victory(lm):
            if active or self._is_cursor_stable(now, stability):
                target = RockerState.NEUTRAL
        elif active and self._is_pointing(lm):
            target = RockerState.SCROLL_UP
        elif active and self._is_closed_fist(lm):
            target = RockerState.SCROLL_DOWN

        if target is not None:
            self._rocker_last_pose_seen = now
        if target != self._rocker_candidate:
            self._rocker_candidate = target
            self._rocker_candidate_since = now

        if target is None:
            if active and now - self._rocker_last_pose_seen > ROCKER_TIMEOUT_MS:
                return self._leave_rocker()
            return None
        settle = ROCKER_DEBOUNCE_MS if active else ROCKER_ENTER_MS
        if target == self.rocker_state or now - self._rocker_candidate_since < settle:
            return None

        previous, self.rocker_state = self.rocker_state, target
        if target == RockerState.SCROLL_UP:
            return ScrollStart(Direction.UP)
        if target == RockerState.SCROLL_DOWN:
            return ScrollStart(Direction.DOWN)
        if previous in (RockerState.SCROLL_UP, RockerState.SCROLL_DOWN):
            return ScrollStop()
        return None
