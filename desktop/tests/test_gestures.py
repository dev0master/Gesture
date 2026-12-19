"""Tests for the gesture set, the actions they trigger, and saved settings.

Run from desktop/:  python -m unittest discover -s tests
"""

import json
import os
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.dirname(__file__))

from imaa import settings as config  # noqa: E402
from imaa.actions import (CONTINUOUS, DEFAULT_ACTIONS, DISCRETE, FLICK_STEP, FLICK_TICKS,  # noqa: E402
                          ActionRunner, Scroller)
from imaa.gesture_detector import (Axis, Back, Direction, DragDelta, DragEnd, DragStart,  # noqa: E402
                                   Flick, GestureDetector, LongPress, PinchKind, RockerState,
                                   ScrollStart, ScrollStop, SecondaryTap, Tap)
from imaa.pointer import PointerController  # noqa: E402
from test_pointer import ASPECT, FRAME_MS, OPEN, SCREEN, P  # noqa: E402

TOUCH = (-0.60, -0.75)
# Landmarks that differ from the pointing pose (palm lengths, y down).
POSES = {
    "point": {},
    # How people really point: the thumb rests on the curled middle finger.
    "point_thumb_on_middle": {4: (-0.05, -0.36)},
    "victory": {4: (0.10, -0.20), 10: (0.02, -0.90), 11: (0.03, -1.20), 12: (0.04, -1.45)},
    "fist": {4: (-0.10, -0.30), 6: (-0.30, -0.55), 7: (-0.28, -0.40), 8: (-0.25, -0.30)},
    "pinky": {6: (-0.30, -0.55), 7: (-0.28, -0.40), 8: (-0.25, -0.30),
              18: (0.50, -0.70), 19: (0.52, -0.95), 20: (0.55, -1.15)},
    "pinch": {4: TOUCH, 8: TOUCH, 12: (0.0, -1.30)},
    "pinch_middle": {4: TOUCH, 12: TOUCH, 8: (-0.40, -1.30)},
    "pinch_three": {4: TOUCH, 8: TOUCH, 12: TOUCH},
}


def pose(name, x=0.5, y=0.6, scale=0.2):
    pts = {**OPEN, **POSES[name]}
    return [P(x=x + pts[i][0] * scale / ASPECT, y=y + pts[i][1] * scale) for i in range(21)]


class Rig:
    """Feeds poses to a detector; positions are in palm lengths from center,
    as the user sees them (x: right, y: down)."""

    def __init__(self, scale=0.2, **options):
        self.det = GestureDetector(pointer_landmark=5, stability_relative=0.25, aspect=ASPECT)
        for key, value in options.items():
            setattr(self.det, key, value)
        self.scale, self.t = scale, 1000.0
        self.x = self.y = 0.0
        self.events = []
        self.result = None

    def frame(self, name):
        self.t += FRAME_MS
        lm = None if name is None else pose(
            name, 0.5 - self.x * self.scale / ASPECT, 0.6 + self.y * self.scale, self.scale)
        self.result = self.det.process(lm, self.t)
        if self.result.event is not None:
            self.events.append(self.result.event)
        return lm

    def hold(self, name, ms):
        for _ in range(round(ms / FRAME_MS)):
            self.frame(name)
        return self

    def move(self, name, dx=0.0, dy=0.0, ms=200):
        n = max(1, round(ms / FRAME_MS))
        for _ in range(n):
            self.x += dx / n
            self.y += dy / n
            self.frame(name)
        return self

    def kinds(self):
        return [type(e) for e in self.events]


class PinchTests(unittest.TestCase):
    def test_quick_pinches(self):
        for name, expected in (("pinch", Tap), ("pinch_middle", SecondaryTap), ("pinch_three", Tap)):
            with self.subTest(name):
                rig = Rig().hold("point", 400).hold(name, 200).hold("point", 500)
                self.assertEqual(rig.kinds(), [expected])

    def test_long_press_only_for_index(self):
        self.assertEqual(Rig().hold("point", 400).hold("pinch", 900).hold("point", 300).kinds(), [LongPress])
        self.assertEqual(Rig().hold("point", 400).hold("pinch_middle", 900).hold("point", 300).kinds(),
                         [SecondaryTap])

    def test_thumb_resting_on_curled_middle_is_not_a_pinch(self):
        rig = Rig().hold("point_thumb_on_middle", 1000).move("point_thumb_on_middle", dx=1.0, ms=800)
        self.assertEqual(rig.events, [])
        self.assertFalse(rig.result.cursor.pressed)

    def test_drag_directions_near_and_far(self):
        cases = (("pinch", 1, 0, PinchKind.PRIMARY, Axis.HORIZONTAL),
                 ("pinch", -1, 0, PinchKind.PRIMARY, Axis.HORIZONTAL),
                 ("pinch", 0, 1, PinchKind.PRIMARY, Axis.VERTICAL),
                 ("pinch", 0, -1, PinchKind.PRIMARY, Axis.VERTICAL),
                 ("pinch_middle", 1, 0, PinchKind.SECONDARY, Axis.HORIZONTAL))
        for scale in (0.12, 0.2, 0.3):
            for name, dx, dy, kind, axis in cases:
                with self.subTest(name=name, dx=dx, dy=dy, scale=scale):
                    rig = Rig(scale).hold("point", 400).hold(name, 100)
                    rig.move(name, dx, dy, 500).hold("point", 300)
                    self.assertEqual(rig.events[0].kind, kind)
                    self.assertEqual(rig.events[0].axis, axis)
                    self.assertEqual(rig.kinds()[0], DragStart)
                    self.assertEqual(set(rig.kinds()[1:-1]), {DragDelta})
                    self.assertEqual(rig.events[-1], DragEnd(kind, axis))
                    self.assertAlmostEqual(rig.events[-2].total, dx + dy, delta=0.1)

    def test_small_movement_is_still_a_click(self):
        rig = Rig().hold("point", 400).hold("pinch", 100).move("pinch", dx=0.2, ms=150).hold("point", 300)
        self.assertEqual(rig.kinds(), [Tap])

    def test_losing_the_hand(self):
        rig = Rig().hold("point", 400).hold("pinch", 100).move("pinch", dx=1.0, ms=300).hold(None, 300)
        self.assertEqual(rig.kinds().count(DragEnd), 1)
        self.assertEqual(rig.kinds()[-1], DragEnd)
        self.assertEqual(Rig().hold("point", 400).hold("pinch", 200).hold(None, 300).events, [])

    def test_unassigned_gestures_are_off(self):
        rig = Rig(secondary_enabled=False).hold("point", 400).hold("pinch_middle", 500)
        self.assertEqual(rig.events, [])
        self.assertFalse(rig.result.cursor.pressed)
        rig = Rig(drag_kinds=frozenset()).hold("point", 400).hold("pinch", 100)
        rig.move("pinch", dx=0.6, ms=200).hold("point", 300)
        self.assertEqual(rig.kinds(), [Tap])


class PoseTests(unittest.TestCase):
    def test_flicks_near_and_far(self):
        for scale in (0.12, 0.2, 0.3):
            for name, dy, direction in (("point", -1.2, Direction.UP), ("victory", 1.2, Direction.DOWN)):
                with self.subTest(name=name, scale=scale):
                    rig = Rig(scale).hold(name, 200).move(name, dy=dy, ms=200).move(name, dy=-dy, ms=500)
                    self.assertEqual(rig.events, [Flick(direction)])

    def test_not_flicks(self):
        for name, dx, dy, ms in (("point", 0, 1.2, 200), ("victory", 0, -1.2, 200),
                                 ("point", 1.2, -0.6, 200), ("point", 0, -1.2, 800)):
            with self.subTest(name=name, dx=dx, dy=dy, ms=ms):
                self.assertEqual(Rig().hold(name, 200).move(name, dx, dy, ms).events, [])

    def test_scroll_mode_still_works(self):
        rig = Rig().hold("victory", 800)
        self.assertEqual(rig.det.rocker_state, RockerState.NEUTRAL)
        rig.hold("point", 400).hold("victory", 300).hold("fist", 400).hold("victory", 300)
        self.assertEqual(rig.events, [ScrollStart(Direction.UP), ScrollStop(),
                                      ScrollStart(Direction.DOWN), ScrollStop()])
        rig.hold(None, 1200)
        self.assertEqual(rig.det.rocker_state, RockerState.INACTIVE)

    def test_flick_down_then_pointing_does_not_start_scrolling(self):
        rig = Rig().hold("victory", 800).move("victory", dy=1.2, ms=200)
        rig.move("victory", dy=-1.2, ms=400).hold("point", 1000)
        self.assertEqual(rig.events, [Flick(Direction.DOWN)])

    def test_pinching_leaves_scroll_mode(self):
        rig = Rig().hold("victory", 800).hold("point", 600).hold("pinch", 200).hold("point", 1000)
        self.assertEqual(rig.kinds(), [ScrollStart, ScrollStop, Tap])

    def test_scroll_mode_can_be_turned_off(self):
        rig = Rig(rocker_enabled=False).hold("victory", 800).hold("point", 600).hold("fist", 600)
        self.assertEqual(rig.events, [])

    def test_back(self):
        self.assertEqual(Rig().hold("pinky", 1000).kinds(), [Back])
        self.assertEqual(Rig().hold("pinky", 600).events, [])

    def test_flick_does_not_move_the_pointer(self):
        for back_ms in (250, 500, 750):           # how slowly the hand returns
            rig, ptr = Rig(), PointerController(*SCREEN)

            def feed(dx, dy, ms):
                n = round(ms / FRAME_MS)
                for _ in range(n):
                    rig.x += dx / n
                    rig.y += dy / n
                    lm = rig.frame("point")
                    pos = ptr.update(lm, ASPECT, False, rig.t, (960.0, 540.0))
                    if isinstance(rig.result.event, Flick):
                        pos = ptr.undo_flick(rig.t)
                return pos

            with self.subTest(back_ms=back_ms):
                before = feed(0, 0, 600)
                feed(0, -1.2, 200)
                after = feed(0, 1.2, back_ms)
                after = feed(0, 0, 300)
                self.assertEqual(rig.kinds(), [Flick])
                self.assertLess(abs(after[1] - before[1]), 30.0)
                moved = feed(0.5, 0, 400)         # and then it follows the hand again
                self.assertGreater(moved[0] - after[0], 100.0)


class FakeIO:
    def __init__(self):
        self.calls = []

    def __getattr__(self, name):
        return lambda *args: self.calls.append((name, *args))


class FakeScroller:
    def __init__(self):
        self.calls = []

    def start(self, d): self.calls.append(("start", d))
    def flick(self, d): self.calls.append(("flick", d))
    def stop(self): self.calls.append(("stop",))


class ActionTests(unittest.TestCase):
    def run_events(self, events, actions=None, gap_ms=33.0):
        io, scroller = FakeIO(), FakeScroller()
        runner = ActionRunner(io, scroller, actions)
        for i, event in enumerate(events):
            runner.handle(event, 1000.0 + i * gap_ms, lambda: (10, 20))
        return io.calls, scroller.calls

    def drag(self, kind, axis, total, steps=20):
        d = total / steps
        return ([DragStart(kind, axis, 0.0)]
                + [DragDelta(kind, axis, d, d * (i + 1)) for i in range(steps)] + [DragEnd(kind, axis)])

    def test_defaults(self):
        self.assertEqual(self.run_events([Tap(0, 0)])[0], [("left_click", 10, 20)])
        self.assertEqual(self.run_events([LongPress(0, 0)])[0], [("right_click", 10, 20)])
        self.assertEqual(self.run_events([SecondaryTap()]), ([], []))
        self.assertEqual(self.run_events([Back()])[0], [("system_action", "back")])
        self.assertEqual(self.run_events([Flick(Direction.UP)])[1], [("flick", Direction.UP)])
        self.assertEqual(self.run_events([Flick(Direction.DOWN)])[1], [("flick", Direction.DOWN)])

    def test_volume_follows_the_hand(self):
        up, _ = self.run_events(self.drag(PinchKind.PRIMARY, Axis.VERTICAL, -0.85))
        down, _ = self.run_events(self.drag(PinchKind.PRIMARY, Axis.VERTICAL, 0.85))
        self.assertEqual(up, [("system_action", "volume_up")] * 10)
        self.assertEqual(down, [("system_action", "volume_down")] * 10)

    def test_seek(self):
        right, _ = self.run_events(self.drag(PinchKind.PRIMARY, Axis.HORIZONTAL, 0.95), gap_ms=100)
        left, _ = self.run_events(self.drag(PinchKind.PRIMARY, Axis.HORIZONTAL, -0.95), gap_ms=100)
        self.assertEqual(right, [("system_action", "seek_forward")] * 3)
        self.assertEqual(left, [("system_action", "seek_back")] * 3)

    def test_sideways_scroll_follows_pauses_and_stops(self):
        k, a = PinchKind.SECONDARY, Axis.HORIZONTAL
        _, calls = self.run_events([DragStart(k, a, 0.4), DragDelta(k, a, -0.35, 0.05),
                                    DragDelta(k, a, -0.45, -0.4), DragEnd(k, a)])
        self.assertEqual(calls, [("start", Direction.RIGHT), ("stop",), ("start", Direction.LEFT), ("stop",)])

    def test_any_drag_action_stops_at_the_end(self):
        for action in CONTINUOUS:
            for kind, axis in ((PinchKind.PRIMARY, Axis.VERTICAL), (PinchKind.PRIMARY, Axis.HORIZONTAL),
                               (PinchKind.SECONDARY, Axis.HORIZONTAL), (PinchKind.SECONDARY, Axis.VERTICAL)):
                mapping = {g: action for g in ("pinch_vertical", "pinch_horizontal", "two_finger_horizontal")}
                with self.subTest(action=action, kind=kind, axis=axis):
                    _, calls = self.run_events(self.drag(kind, axis, 1.0), mapping)
                    self.assertEqual(calls[-1], ("stop",))

    def test_every_action_is_wired_and_named(self):
        from imaa import win32
        from imaa.app import STRINGS
        for action in DISCRETE:
            calls, scrolls = self.run_events([Tap(0, 0)], {"tap": action})
            with self.subTest(action):
                self.assertEqual(bool(calls or scrolls), action != "none")
                if calls and calls[0][0] == "system_action":
                    self.assertTrue(action == "lock_screen" or action in win32.SYSTEM_KEYS)
                else:
                    self.assertTrue(all(hasattr(win32, c[0]) for c in calls))
        for lang, strings in STRINGS.items():
            with self.subTest(lang):
                self.assertEqual(set(strings["actions"]), set(DISCRETE) | set(CONTINUOUS))
                self.assertEqual(set(strings["gestures"]), set(DEFAULT_ACTIONS))
                self.assertEqual(set(strings), set(STRINGS["en"]))

    def test_scroller_thread(self):
        io = FakeIO()
        done = threading.Event()
        scroller = Scroller(io)
        try:
            scroller.flick(Direction.UP)
            deadline = time.monotonic() + 5
            while len(io.calls) < FLICK_TICKS and time.monotonic() < deadline:
                done.wait(0.01)
            done.wait(0.1)
            self.assertEqual(io.calls, [("wheel", -FLICK_STEP, False)] * FLICK_TICKS)
            io.calls.clear()
            scroller.start(Direction.RIGHT)
            done.wait(0.2)
            scroller.stop()
            done.wait(0.1)
            count = len(io.calls)
            self.assertGreater(count, 0)
            self.assertTrue(all(c[1] < 0 and c[2] for c in io.calls))
            done.wait(0.2)
            self.assertEqual(len(io.calls), count, "must stay stopped")
        finally:
            scroller.close()


class SettingsTests(unittest.TestCase):
    def load(self, content):
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "settings.json")
            with open(path, "w", encoding="utf-8") as f:
                f.write(content)
            return config.load(path)

    def test_round_trip(self):
        settings = config.defaults()
        settings.update(camera=2, speed=1.5, drag_threshold=0.5, show_hand=False, scroll_mode=False)
        settings["actions"]["secondary_tap"] = "double_click"
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "Imaa", "settings.json")
            config.save(settings, path)
            self.assertEqual(config.load(path), settings)

    def test_file_from_0_1_2_keeps_its_values(self):
        loaded = self.load('{"camera": 1, "speed": 1.4}')
        self.assertEqual(loaded, dict(config.defaults(), camera=1, speed=1.4))

    def test_bad_values_fall_back(self):
        bad = {"camera": 9, "speed": "fast", "drag_threshold": 99, "show_hand": 1,
               "actions": {"tap": "explode", "pinch_vertical": "click", "back": [1], "flick_up": "none"}}
        expected = config.defaults()
        expected["drag_threshold"] = config.DRAG_MAX
        expected["actions"]["flick_up"] = "none"
        self.assertEqual(self.load(json.dumps(bad)), expected)
        for content in ("", "[]", "null", '{"actions": 3, "camera": true, "speed": NaN}'):
            with self.subTest(content):
                self.assertEqual(self.load(content), config.defaults())


if __name__ == "__main__":
    unittest.main()
