"""Turns recognized gestures into PC actions, following the user's mapping.

The desktop counterpart of Android's GestureAction.kt + the dispatch half of
GestureAccessibilityService.kt. ``io`` is the win32 module (or a fake in tests).
"""

from __future__ import annotations

import threading
import time
from typing import Callable, Optional

from .gesture_detector import (Axis, Back, Direction, DragDelta, DragEnd, DragStart, Flick,
                               LongPress, PinchKind, ScrollStart, ScrollStop, SecondaryTap, Tap)

NONE = "none"

# One-shot actions, in menu order.
DISCRETE = (NONE, "click", "right_click", "double_click", "back", "show_desktop", "task_view",
            "notifications", "quick_settings", "start_menu", "lock_screen", "screenshot",
            "play_pause", "next_track", "prev_track", "volume_up", "volume_down",
            "scroll_down", "scroll_up", "scroll_right", "scroll_left")
# Actions that follow a pinch-drag.
CONTINUOUS = (NONE, "volume", "seek", "scroll", "scroll_horizontal")

# Gesture -> default action. Same defaults as Android.
DISCRETE_DEFAULTS = {
    "tap": "click",
    "long_press": "right_click",
    "secondary_tap": NONE,
    "back": "back",
    "flick_up": "scroll_down",
    "flick_down": "scroll_up",
}
CONTINUOUS_DEFAULTS = {
    "pinch_vertical": "volume",
    "pinch_horizontal": "seek",
    "two_finger_horizontal": "scroll_horizontal",
}
DEFAULT_ACTIONS = {**DISCRETE_DEFAULTS, **CONTINUOUS_DEFAULTS}

# Drag distances, in palm lengths (about 9 cm).
VOLUME_STEP = 0.08          # one 2% volume step
SEEK_STEP = 0.30            # one arrow-key press
SEEK_MIN_INTERVAL_MS = 250
SCROLL_DEAD_ZONE = 0.15     # bring the hand back this close to pause scrolling

# Continuous scroll: wheel units per tick, tick length.
SCROLL_STEP, SCROLL_TICK_S = 30, 0.075
# One flick: 5 wheel notches spread over a quarter second.
FLICK_STEP, FLICK_TICKS, FLICK_TICK_S = 40, 15, 0.016

# How content moves -> (horizontal wheel?, sign). Content moving up reveals
# what's below, which on a PC is wheel-down.
_WHEEL = {
    Direction.UP: (False, -1),
    Direction.DOWN: (False, 1),
    Direction.LEFT: (True, 1),
    Direction.RIGHT: (True, -1),
}


class Scroller:
    """Sends wheel events from its own thread: steady scrolling and flicks."""

    def __init__(self, io) -> None:
        self._io = io
        self._direction: Optional[Direction] = None
        self._flick: Optional[Direction] = None
        self._flick_ticks = 0
        self._lock = threading.Lock()
        self._wake = threading.Event()
        self._quit = False
        threading.Thread(target=self._run, name="imaa-scroll", daemon=True).start()

    def start(self, direction: Direction) -> None:
        with self._lock:
            self._direction = direction
        self._wake.set()

    def flick(self, direction: Direction) -> None:
        with self._lock:
            self._flick, self._flick_ticks = direction, FLICK_TICKS
        self._wake.set()

    def stop(self) -> None:
        with self._lock:
            self._direction = None
            self._flick_ticks = 0

    def close(self) -> None:
        self._quit = True
        self.stop()
        self._wake.set()

    def _run(self) -> None:
        while not self._quit:
            with self._lock:
                if self._flick_ticks > 0:
                    self._flick_ticks -= 1
                    direction, step, pause = self._flick, FLICK_STEP, FLICK_TICK_S
                else:
                    direction, step, pause = self._direction, SCROLL_STEP, SCROLL_TICK_S
            if direction is None:
                self._wake.wait()
                self._wake.clear()
                continue
            horizontal, sign = _WHEEL[direction]
            self._io.wheel(sign * step, horizontal)
            time.sleep(pause)


class ActionRunner:
    def __init__(self, io, scroller, actions: Optional[dict] = None) -> None:
        self._io = io
        self._scroller = scroller
        self.actions = dict(DEFAULT_ACTIONS, **(actions or {}))
        self._accum = 0.0
        self._last_seek = -1e9

    def handle(self, event, now_ms: float, snap: Callable[[], tuple[int, int]]) -> None:
        """``snap`` moves the mouse to the (frozen) pointer target and returns
        it, so clicks land there and not where a finger went."""
        if isinstance(event, Tap):
            self._discrete("tap", snap)
        elif isinstance(event, LongPress):
            self._discrete("long_press", snap)
        elif isinstance(event, SecondaryTap):
            self._discrete("secondary_tap", snap)
        elif isinstance(event, Back):
            self._discrete("back", snap)
        elif isinstance(event, Flick):
            self._discrete("flick_up" if event.direction == Direction.UP else "flick_down", snap)
        elif isinstance(event, DragStart):
            self._accum = 0.0
            self._last_seek = -1e9
            snap()   # wheel events go to the window under the pointer
            self._drag(event.kind, event.axis, 0.0, event.total, now_ms)
        elif isinstance(event, DragDelta):
            self._drag(event.kind, event.axis, event.delta, event.total, now_ms)
        elif isinstance(event, (DragEnd, ScrollStop)):
            self._scroller.stop()
        elif isinstance(event, ScrollStart):
            self._scroller.start(event.direction)

    # ------------------------------------------------------------------
    def _discrete(self, gesture: str, snap) -> None:
        action = self.actions[gesture]
        io = self._io
        if action == NONE:
            return
        if action in ("click", "right_click", "double_click"):
            x, y = snap()
            {"click": io.left_click, "right_click": io.right_click,
             "double_click": io.double_click}[action](x, y)
        elif action.startswith("scroll_"):
            snap()
            self._scroller.flick({"scroll_down": Direction.UP, "scroll_up": Direction.DOWN,
                                  "scroll_right": Direction.LEFT, "scroll_left": Direction.RIGHT}[action])
        else:
            io.system_action(action)

    def _drag(self, kind: PinchKind, axis: Axis, delta: float, total: float, now_ms: float) -> None:
        if kind == PinchKind.PRIMARY:
            gesture = "pinch_vertical" if axis == Axis.VERTICAL else "pinch_horizontal"
        elif axis == Axis.HORIZONTAL:
            gesture = "two_finger_horizontal"
        else:
            return
        action = self.actions[gesture]
        if action == "volume":
            # On a vertical drag up is louder; on a horizontal one, right is.
            for step in self._steps(-delta if axis == Axis.VERTICAL else delta, VOLUME_STEP):
                self._io.system_action("volume_up" if step > 0 else "volume_down")
        elif action == "seek":
            for step in self._steps(delta if axis == Axis.HORIZONTAL else -delta, SEEK_STEP):
                if now_ms - self._last_seek >= SEEK_MIN_INTERVAL_MS:
                    self._last_seek = now_ms
                    self._io.system_action("seek_forward" if step > 0 else "seek_back")
        elif action == "scroll":
            self._steer(total, Direction.DOWN, Direction.UP)
        elif action == "scroll_horizontal":
            self._steer(total, Direction.RIGHT, Direction.LEFT)

    def _steps(self, amount: float, size: float) -> list[int]:
        """Accumulate motion and return one +1/-1 per whole step covered."""
        self._accum += amount
        count = int(abs(self._accum) / size)
        sign = 1 if self._accum > 0 else -1
        self._accum -= sign * count * size
        return [sign] * count

    def _steer(self, total: float, positive: Direction, negative: Direction) -> None:
        """The page follows the hand; returning to the start pauses it."""
        if abs(total) < SCROLL_DEAD_ZONE:
            self._scroller.stop()
        else:
            self._scroller.start(positive if total > 0 else negative)
