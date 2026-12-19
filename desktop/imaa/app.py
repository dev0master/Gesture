"""Imaa for Windows: control your PC with hand gestures from the webcam.

Pipeline (mirrors the Android app):
  webcam frame -> MediaPipe HandLandmarker -> GestureDetector -> ActionRunner -> Win32
                                          \\-> PointerController -> mouse pointer
The UI thread draws the overlays (cursor dot, scroll-mode circles, hand wireframe).
"""

from __future__ import annotations

import math
import os
import sys
import threading
import time
import tkinter as tk
import types
from tkinter import ttk
from typing import Optional

from . import settings as config
from . import win32
from .actions import (CONTINUOUS, CONTINUOUS_DEFAULTS, DEFAULT_ACTIONS, DISCRETE, NONE,
                      ActionRunner, Scroller)
from .gesture_detector import (CursorState, Flick, GestureDetector, PinchKind,
                               RockerState)
from .pointer import PointerController

APP_VERSION = "0.1.3"
MODEL_NAME = "hand_landmarker.task"

# Pointer glide: updates per second and fraction of the remaining distance
# covered each update (higher = snappier, lower = silkier).
MOVER_HZ = 144
MOVER_EASING = 0.35
# Before a pinch counts as a click, the index knuckle must have stayed within
# this fraction of the hand's size for a quarter second.
CLICK_STILLNESS = 0.25
# Hide the cursor dot this long after the hand leaves the frame.
OVERLAY_HIDE_DELAY_S = 0.3
HOTKEY_VK = ord("G")

BG = "#0E1117"
SURFACE = "#161B22"
TEXT = "#E6EDF3"
MUTED = "#8B949E"
PRIMARY = "#1F6FEB"
DANGER = "#DA3633"
ROCKER_COLORS = {"top": "#1F6FEB", "mid": "#B4B4B4", "bottom": "#F57C00"}
TRANSPARENT_KEY = "#010203"
FONT = "Segoe UI"

STRINGS = {
    "en": {
        "title": "Imaa",
        "subtitle": "Control your computer with hand gestures",
        "camera": "Camera",
        "speed": "Pointer speed",
        "start": "Start",
        "stop": "Stop",
        "stopped": "Stopped",
        "starting": "Starting camera…",
        "running": "Running: show your hand to the camera",
        "no_camera": "Could not open camera {idx}. Try another camera number.",
        "no_model": "Hand model file is missing.",
        "error": "Error: {msg}",
        "guide_title": "Gestures (defaults)",
        "guide": [
            ("☝", "Point with your index finger and move your hand"),
            ("✋", "Hide your hand to reposition, like lifting a mouse"),
            ("👌", "Hold still, then pinch thumb + index: click"),
            ("👌", "Hold the pinch ~0.6 s: right-click"),
            ("☝", "Index finger up, quick flick up: scroll down"),
            ("✌", "Two fingers up, quick flick down: scroll up"),
            ("👌", "Pinch, then drag up or down: volume"),
            ("👌", "Pinch, then drag sideways: seek (arrow keys)"),
            ("🤏", "Pinch thumb + middle, drag sideways: scroll sideways"),
            ("✌", "Hold still, then point or fist: scroll down or up nonstop"),
            ("🤙", "Pinky only, hold 1 s: Back"),
        ],
        "settings": "Settings",
        "settings_title": "Settings",
        "section_gestures": "What each gesture does",
        "section_drags": "Pinch and drag",
        "section_more": "More",
        "gestures": {
            "tap": "Quick pinch (thumb + index)",
            "long_press": "Held pinch, ~0.6 s",
            "secondary_tap": "Quick pinch (thumb + middle)",
            "back": "Pinky only, held",
            "flick_up": "Index finger, quick flick up",
            "flick_down": "Two fingers, quick flick down",
            "pinch_vertical": "Thumb + index, up or down",
            "pinch_horizontal": "Thumb + index, sideways",
            "two_finger_horizontal": "Thumb + middle, sideways",
        },
        "actions": {
            "none": "Nothing",
            "click": "Click",
            "right_click": "Right-click",
            "double_click": "Double-click",
            "back": "Back",
            "show_desktop": "Show desktop",
            "task_view": "Open windows (Task View)",
            "notifications": "Notifications",
            "quick_settings": "Quick settings",
            "start_menu": "Start menu",
            "lock_screen": "Lock the PC",
            "screenshot": "Screenshot",
            "play_pause": "Play / pause",
            "next_track": "Next track",
            "prev_track": "Previous track",
            "volume_up": "Volume up",
            "volume_down": "Volume down",
            "scroll_down": "Scroll down",
            "scroll_up": "Scroll up",
            "scroll_right": "Scroll right",
            "scroll_left": "Scroll left",
            "volume": "Volume",
            "seek": "Seek (left / right arrow keys)",
            "scroll": "Scroll up and down",
            "scroll_horizontal": "Scroll sideways",
        },
        "drag_threshold": "Distance before a drag starts",
        "show_hand": "Show the hand wireframe",
        "scroll_mode": "Continuous scroll: victory sign, then point or fist",
        "reset": "Restore defaults",
        "close": "Close",
        "hotkey": "Start or stop from anywhere:",
        "hotkey_busy": "Shortcut taken by another app; use the button:",
    },
    "ar": {
        "title": "إيماءة",
        "subtitle": "تحكّم بالكمبيوتر بإيماءات اليد",
        "camera": "الكاميرا",
        "speed": "سرعة المؤشر",
        "start": "تشغيل",
        "stop": "إيقاف",
        "stopped": "متوقف",
        "starting": "جارٍ تشغيل الكاميرا…",
        "running": "يعمل: أظهر يدك أمام الكاميرا",
        "no_camera": "تعذّر فتح الكاميرا {idx}. جرّب رقم كاميرا آخر.",
        "no_model": "ملف نموذج اليد غير موجود.",
        "error": "خطأ: {msg}",
        "guide_title": "الإيماءات (الافتراضية)",
        "guide": [
            ("☝", "أشِر بالسبابة وحرّك يدك لتحريك المؤشر"),
            ("✋", "أخفِ يدك لتعيد تموضعها، مثل رفع الماوس"),
            ("👌", "ثبّت يدك ثم اقرص الإبهام مع السبابة: نقرة"),
            ("👌", "أبقِ القرصة نحو نصف ثانية: نقرة يمين"),
            ("☝", "السبابة وحدها، حركة سريعة للأعلى: تمرير للأسفل"),
            ("✌", "السبابة والوسطى، حركة سريعة للأسفل: تمرير للأعلى"),
            ("👌", "اقرص ثم اسحب للأعلى أو الأسفل: الصوت"),
            ("👌", "اقرص ثم اسحب يميناً أو يساراً: تقديم وإرجاع"),
            ("🤏", "اقرص الإبهام مع الوسطى واسحب جانبياً: تمرير أفقي"),
            ("✌", "ثبّتها، ثم السبابة أو القبضة: تمرير مستمر"),
            ("🤙", "الخنصر وحده لمدة ثانية: رجوع"),
        ],
        "settings": "الإعدادات",
        "settings_title": "الإعدادات",
        "section_gestures": "ما تفعله كل إيماءة",
        "section_drags": "القرص مع السحب",
        "section_more": "خيارات أخرى",
        "gestures": {
            "tap": "قرصة سريعة (الإبهام والسبابة)",
            "long_press": "قرصة مطوّلة، نحو نصف ثانية",
            "secondary_tap": "قرصة سريعة (الإبهام والوسطى)",
            "back": "رفع الخنصر وحده",
            "flick_up": "السبابة، حركة سريعة للأعلى",
            "flick_down": "السبابة والوسطى، حركة سريعة للأسفل",
            "pinch_vertical": "الإبهام والسبابة، أعلى أو أسفل",
            "pinch_horizontal": "الإبهام والسبابة، يمين أو يسار",
            "two_finger_horizontal": "الإبهام والوسطى، يمين أو يسار",
        },
        "actions": {
            "none": "لا شيء",
            "click": "نقرة",
            "right_click": "نقرة يمين",
            "double_click": "نقرة مزدوجة",
            "back": "رجوع",
            "show_desktop": "إظهار سطح المكتب",
            "task_view": "النوافذ المفتوحة",
            "notifications": "الإشعارات",
            "quick_settings": "الإعدادات السريعة",
            "start_menu": "قائمة ابدأ",
            "lock_screen": "قفل الكمبيوتر",
            "screenshot": "لقطة شاشة",
            "play_pause": "تشغيل / إيقاف الوسائط",
            "next_track": "المقطع التالي",
            "prev_track": "المقطع السابق",
            "volume_up": "رفع الصوت",
            "volume_down": "خفض الصوت",
            "scroll_down": "تمرير للأسفل",
            "scroll_up": "تمرير للأعلى",
            "scroll_right": "تمرير لليمين",
            "scroll_left": "تمرير لليسار",
            "volume": "مستوى الصوت",
            "seek": "تقديم وإرجاع (أسهم لوحة المفاتيح)",
            "scroll": "تمرير عمودي مستمر",
            "scroll_horizontal": "تمرير أفقي مستمر",
        },
        "drag_threshold": "المسافة قبل أن يبدأ السحب",
        "show_hand": "إظهار شبكة اليد",
        "scroll_mode": "التمرير المستمر: علامة النصر ثم السبابة أو القبضة",
        "reset": "إعادة القيم الافتراضية",
        "close": "إغلاق",
        "hotkey": "للتشغيل أو الإيقاف من أي مكان اضغط",
        "hotkey_busy": "الاختصار مستخدم من برنامج آخر، استخدم الزر بدلاً من",
    },
}


# ----------------------------------------------------------------------------
# Resources
# ----------------------------------------------------------------------------
def find_model() -> Optional[str]:
    here = os.path.dirname(os.path.abspath(__file__))
    candidates = [
        os.path.join(getattr(sys, "_MEIPASS", here), MODEL_NAME),
        os.path.join(here, "..", MODEL_NAME),
        os.path.join(here, "..", "..", "app", "src", "main", "assets", "models", MODEL_NAME),
    ]
    for path in candidates:
        if os.path.isfile(path):
            return os.path.abspath(path)
    return None


def _import_mediapipe():
    """Import MediaPipe Tasks without dragging in matplotlib.

    mediapipe's drawing utilities import matplotlib at module load, but Imaa
    never draws. The release build leaves matplotlib out to save ~30 MB, so we
    satisfy that import with an empty stand-in.
    """
    try:
        import matplotlib.pyplot  # noqa: F401
    except ImportError:
        mpl = types.ModuleType("matplotlib")
        mpl.pyplot = types.ModuleType("matplotlib.pyplot")
        sys.modules["matplotlib"] = mpl
        sys.modules["matplotlib.pyplot"] = mpl.pyplot
    import mediapipe as mp
    from mediapipe.tasks.python import BaseOptions, vision
    return mp, BaseOptions, vision


# ----------------------------------------------------------------------------
# Smooth pointer motion
# ----------------------------------------------------------------------------
class CursorMover(threading.Thread):
    """Glides the real mouse pointer toward the target at display rate.

    Detection runs at camera speed (~30 fps); moving the pointer only then
    looks steppy. This thread eases toward the latest target ~144 times a
    second, so motion is fluid. It only drives the mouse while a hand is in
    view, so the physical mouse works normally otherwise.
    """

    def __init__(self) -> None:
        super().__init__(name="imaa-cursor", daemon=True)
        self._lock = threading.Lock()
        self._quit = threading.Event()
        self._target: Optional[tuple[float, float]] = None
        self._current: Optional[tuple[float, float]] = None
        self._last_set: Optional[tuple[int, int]] = None
        self.active = False

    def engage(self) -> None:
        with self._lock:
            if not self.active:
                x, y = win32.cursor_pos()
                self._current = self._target = (float(x), float(y))
                self._last_set = (x, y)
                self.active = True

    def release(self) -> None:
        with self._lock:
            self.active = False

    def position(self) -> tuple[float, float]:
        with self._lock:
            if self._current is not None:
                return self._current
        x, y = win32.cursor_pos()
        return float(x), float(y)

    def set_target(self, target: tuple[float, float]) -> None:
        with self._lock:
            self._target = target

    def snap(self) -> tuple[int, int]:
        """Jump straight to the target (used right before a click)."""
        with self._lock:
            if self._target is not None:
                self._current = self._target
            x, y = (round(v) for v in (self._current or win32.cursor_pos()))
            win32.move_cursor(x, y)
            self._last_set = (x, y)
            return x, y

    def close(self) -> None:
        self._quit.set()

    def run(self) -> None:
        period = 1.0 / MOVER_HZ
        while not self._quit.is_set():
            with self._lock:
                if self.active and self._target is not None and self._current is not None:
                    cx, cy = self._current
                    tx, ty = self._target
                    cx += (tx - cx) * MOVER_EASING
                    cy += (ty - cy) * MOVER_EASING
                    if abs(tx - cx) < 0.3 and abs(ty - cy) < 0.3:
                        cx, cy = tx, ty
                    self._current = (cx, cy)
                    pos = (round(cx), round(cy))
                    if pos != self._last_set:
                        win32.move_cursor(*pos)
                        self._last_set = pos
            time.sleep(period)


# ----------------------------------------------------------------------------
# Camera + detection engine
# ----------------------------------------------------------------------------
class Engine(threading.Thread):
    def __init__(self, model_path: str, settings: dict) -> None:
        super().__init__(name="imaa-engine", daemon=True)
        self.camera_index = settings["camera"]
        self.model_path = model_path
        self._stop_event = threading.Event()
        self.status: str = "starting"
        self.error: str = ""
        # Latest state for the UI thread (screen pixels).
        self.cursor: Optional[tuple[int, int, bool]] = None
        self.rocker: RockerState = RockerState.INACTIVE
        self.hand: Optional[list[tuple[float, float]]] = None   # 21 landmarks, image coords
        screen_w, screen_h = win32.screen_size()
        self.pointer = PointerController(screen_w, screen_h)
        # Click gating watches the index knuckle (still while pinching) and
        # scales its stillness threshold with hand size (same near or far).
        self.detector = GestureDetector(pointer_landmark=5, stability_relative=CLICK_STILLNESS)
        self._mover = CursorMover()
        self._scroller = Scroller(win32)
        self._runner = ActionRunner(win32, self._scroller)
        self.apply_settings(settings)

    def apply_settings(self, settings: dict) -> None:
        """Safe to call while running: each assignment is atomic."""
        actions = dict(settings["actions"])
        self.pointer.speed = settings["speed"]
        self._runner.actions = actions

        def used(*gestures: str) -> bool:
            return any(actions[g] != NONE for g in gestures)

        det = self.detector
        det.drag_activation = settings["drag_threshold"]
        det.rocker_enabled = settings["scroll_mode"]
        det.flick_up_enabled = used("flick_up")
        det.flick_down_enabled = used("flick_down")
        det.secondary_enabled = used("secondary_tap", "two_finger_horizontal")
        det.drag_kinds = frozenset(
            kind for kind, on in ((PinchKind.PRIMARY, used("pinch_vertical", "pinch_horizontal")),
                                  (PinchKind.SECONDARY, used("two_finger_horizontal"))) if on)

    def stop(self) -> None:
        self._stop_event.set()

    def run(self) -> None:
        self._mover.start()
        try:
            self._run()
        except Exception as exc:  # surface any failure in the UI
            self.error = str(exc) or exc.__class__.__name__
            self.status = "error"
        finally:
            self._scroller.close()
            self._mover.close()
            self.cursor = None
            self.hand = None
            self.rocker = RockerState.INACTIVE

    def _open_camera(self):
        import cv2
        for backend in (cv2.CAP_DSHOW, cv2.CAP_MSMF):
            cap = cv2.VideoCapture(self.camera_index, backend)
            if cap.isOpened():
                cap.set(cv2.CAP_PROP_FRAME_WIDTH, 640)
                cap.set(cv2.CAP_PROP_FRAME_HEIGHT, 480)
                cap.set(cv2.CAP_PROP_BUFFERSIZE, 1)
                ok, _ = cap.read()
                if ok:
                    return cap
            cap.release()
        return None

    def _run(self) -> None:
        import cv2
        mp, BaseOptions, vision = _import_mediapipe()

        with open(self.model_path, "rb") as f:
            model = f.read()
        options = vision.HandLandmarkerOptions(
            base_options=BaseOptions(model_asset_buffer=model),
            running_mode=vision.RunningMode.VIDEO,
            num_hands=1,
            min_hand_detection_confidence=0.5,
            min_hand_presence_confidence=0.5,
            min_tracking_confidence=0.5,
        )
        landmarker = vision.HandLandmarker.create_from_options(options)
        cap = self._open_camera()
        if cap is None:
            landmarker.close()
            self.status = "no_camera"
            return

        detector = self.detector
        self.status = "running"
        last_ts = 0
        try:
            while not self._stop_event.is_set():
                ok, frame = cap.read()
                if not ok:
                    time.sleep(0.01)
                    continue
                h, w = frame.shape[:2]
                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                now = time.monotonic() * 1000.0
                ts = int(now)
                if ts <= last_ts:
                    ts = last_ts + 1
                last_ts = ts
                result = landmarker.detect_for_video(
                    mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb), ts)
                hand = result.hand_landmarks[0] if result.hand_landmarks else None
                detector.aspect = w / h
                frame_result = detector.process(hand, now)
                self._apply(hand, w / h, frame_result.cursor, frame_result.event, now)
                self.rocker = detector.rocker_state
                self.hand = [(p.x, p.y) for p in hand] if hand else None
        finally:
            self._scroller.stop()
            self._mover.release()
            cap.release()
            landmarker.close()

    def _apply(self, hand, aspect: float, cursor: Optional[CursorState], event, now: float) -> None:
        if hand is None or cursor is None:
            self.pointer.hand_lost()
            self._mover.release()
            self.cursor = None
        else:
            self._mover.engage()
            target = self.pointer.update(hand, aspect, cursor.pressed, now, self._mover.position())
            self._mover.set_target(target)
            x, y = self._mover.position()
            self.cursor = (round(x), round(y), cursor.pressed)

        if isinstance(event, Flick):
            # Scroll what the user was pointing at before the hand shot up or down.
            target = self.pointer.undo_flick(now)
            if target is not None:
                self._mover.set_target(target)
        if event is not None:
            self._runner.handle(event, now, self._mover.snap)


# ----------------------------------------------------------------------------
# Overlays
# ----------------------------------------------------------------------------
def _overlay_window(root: tk.Tk, w: int, h: int) -> tuple[tk.Toplevel, tk.Canvas]:
    win = tk.Toplevel(root)
    win.overrideredirect(True)
    win.attributes("-topmost", True)
    win.attributes("-transparentcolor", TRANSPARENT_KEY)
    win.configure(bg=TRANSPARENT_KEY)
    canvas = tk.Canvas(win, width=w, height=h, bg=TRANSPARENT_KEY, highlightthickness=0, bd=0)
    canvas.pack()
    win.geometry(f"{w}x{h}+0+0")
    win.update_idletasks()
    win32.make_click_through(win)
    win.withdraw()
    return win, canvas


class CursorOverlay:
    """Translucent dot at the pointer; turns blue and shrinks while pinching."""

    def __init__(self, root: tk.Tk, scale: float) -> None:
        self.size = round(28 * scale)
        self.win, self.canvas = _overlay_window(root, self.size, self.size)
        self._shown = False
        self._pressed: Optional[bool] = None
        self._scale = scale

    def _draw(self, pressed: bool) -> None:
        self.canvas.delete("all")
        s = self.size
        inset = round(s * 0.1) if pressed else 1
        ring = PRIMARY if pressed else "#000000"
        width = max(2, round(2.2 * self._scale)) if pressed else max(1, round(1.5 * self._scale))
        fill = "#F4F4F4" if pressed else "#C8C8C8"
        self.canvas.create_oval(inset, inset, s - inset - 1, s - inset - 1,
                                fill=fill, outline=ring, width=width)

    def update(self, x: int, y: int, pressed: bool) -> None:
        if pressed != self._pressed:
            self._draw(pressed)
            self._pressed = pressed
        self.win.geometry(f"+{x - self.size // 2}+{y - self.size // 2}")
        if not self._shown:
            self.win.deiconify()
            win32.make_click_through(self.win)
            self._shown = True
        self.win.lift()

    def hide(self) -> None:
        if self._shown:
            self.win.withdraw()
            self._shown = False


class RockerOverlay:
    """Three circles on the left edge showing the scroll-mode state."""

    def __init__(self, root: tk.Tk, scale: float, screen_h: int) -> None:
        self.d = round(22 * scale)
        self.gap = round(28 * scale)
        self.w = round(40 * scale)
        self.h = self.d * 3 + self.gap * 2 + round(8 * scale)
        self.scale = scale
        self.win, self.canvas = _overlay_window(root, self.w, self.h)
        self.win.geometry(f"+{round(12 * scale)}+{(screen_h - self.h) // 2}")
        self.state = RockerState.INACTIVE

    def set_state(self, state: RockerState) -> None:
        if state == self.state:
            return
        self.state = state
        if state == RockerState.INACTIVE:
            self.win.withdraw()
            return
        self._draw()
        self.win.deiconify()
        win32.make_click_through(self.win)
        self.win.lift()

    def _draw(self) -> None:
        c, s = self.canvas, self.scale
        c.delete("all")
        cx = self.w / 2
        r = self.d / 2
        cys = [r + 4 * s]
        cys.append(cys[0] + self.d + self.gap)
        cys.append(cys[1] + self.d + self.gap)
        c.create_line(cx, cys[0], cx, cys[2], fill="#9AA0A6", width=max(1, round(2 * s)))
        spec = [
            (cys[0], ROCKER_COLORS["top"], RockerState.SCROLL_UP),
            (cys[1], ROCKER_COLORS["mid"], RockerState.NEUTRAL),
            (cys[2], ROCKER_COLORS["bottom"], RockerState.SCROLL_DOWN),
        ]
        for cy, color, st in spec:
            if st == self.state:
                rr = r * 1.10
                c.create_oval(cx - rr, cy - rr, cx + rr, cy + rr, fill=color, outline="#FFFFFF",
                              width=max(1, round(2 * s)))
            else:
                rr = r * 0.85
                c.create_oval(cx - rr, cy - rr, cx + rr, cy + rr, fill=BG, outline=color,
                              width=max(1, round(2 * s)))


class HandOverlay:
    """Small live wireframe of the tracked hand, bottom center. Fades out when
    the hand rests or leaves, like the Android overlay. No camera image."""

    BONES = ((0, 1), (1, 2), (2, 3), (3, 4), (0, 5), (5, 6), (6, 7), (7, 8), (5, 9), (9, 10),
             (10, 11), (11, 12), (9, 13), (13, 14), (14, 15), (15, 16), (13, 17), (17, 18),
             (18, 19), (19, 20), (0, 17))
    OPACITY = 0.85
    MOTION = 0.008              # fingertip travel that counts as movement
    IDLE_S, LOST_S = 2.5, 0.6   # wait before fading: hand still / hand gone
    FADE_IN_S, FADE_OUT_S = 0.15, 0.8

    def __init__(self, root: tk.Tk, scale: float, screen_w: int, screen_h: int) -> None:
        self.w, self.h = round(146 * scale), round(110 * scale)
        self.pad = 10 * scale
        self.win, self.canvas = _overlay_window(root, self.w, self.h)
        self.win.geometry(f"+{(screen_w - self.w) // 2}+{screen_h - self.h - round(96 * scale)}")
        c, line = self.canvas, max(1, round(1.5 * scale))
        c.create_rectangle(line, line, self.w - line - 1, self.h - line - 1,
                           fill="#08100C", outline="#4CD964", width=line)
        self._bones = [c.create_line(0, 0, 0, 0, fill="#4CD964", width=max(1, round(2 * scale)),
                                     capstyle="round") for _ in self.BONES]
        self.r = 3 * scale
        self._joints = [c.create_oval(0, 0, 0, 0, fill="#5AF082", outline="#125A28") for _ in range(21)]
        self._hand = None
        self._tip: Optional[tuple[float, float]] = None
        self._visible_until = 0.0
        self._alpha = 0.0
        self._last_tick = 0.0
        self._shown = False

    def update(self, hand, now: float) -> None:
        """Call every UI tick with the engine's latest landmarks (or None)."""
        dt, self._last_tick = min(now - self._last_tick, 0.1), now
        if hand is None:
            if self._hand is not None:
                self._visible_until = min(self._visible_until, now + self.LOST_S)
                self._tip = None
        elif hand is not self._hand:
            tip = hand[8]
            if self._tip is None or math.dist(tip, self._tip) > self.MOTION:
                self._visible_until = now + self.IDLE_S
            self._tip = tip
            self._draw(hand)
        self._hand = hand

        if now < self._visible_until:
            alpha = min(self.OPACITY, self._alpha + dt / self.FADE_IN_S)
        else:
            alpha = max(0.0, self._alpha - dt / self.FADE_OUT_S)
        if alpha != self._alpha:
            self._alpha = alpha
            self.win.attributes("-alpha", alpha)
        if (alpha > 0) != self._shown:
            self._shown = alpha > 0
            if self._shown:
                self.win.deiconify()
                win32.make_click_through(self.win)
                self.win.lift()
            else:
                self.win.withdraw()

    def hide(self) -> None:
        self._hand = self._tip = None
        self._visible_until = self._alpha = 0.0
        if self._shown:
            self.win.withdraw()
            self._shown = False

    def _draw(self, hand) -> None:
        # Mirrored, so the user's right hand is on the right.
        pts = [(self.pad + (1 - x) * (self.w - 2 * self.pad), self.pad + y * (self.h - 2 * self.pad))
               for x, y in hand]
        for item, (a, b) in zip(self._bones, self.BONES):
            self.canvas.coords(item, *pts[a], *pts[b])
        for item, (x, y) in zip(self._joints, pts):
            self.canvas.coords(item, x - self.r, y - self.r, x + self.r, y + self.r)


# ----------------------------------------------------------------------------
# Settings window
# ----------------------------------------------------------------------------
class SettingsWindow:
    """Remap gestures and tune them. Changes apply and save immediately."""

    def __init__(self, app: "App") -> None:
        self.app = app
        t, scale = app.t, app.scale
        self.win = win = tk.Toplevel(app.root)
        win.title(t["settings_title"])
        win.configure(bg=BG)
        win.resizable(False, False)
        win.transient(app.root)
        self.side, self.other = ("right", "left") if app.rtl else ("left", "right")
        self.anchor = "e" if app.rtl else "w"
        self.pad = tk.Frame(win, bg=BG, padx=20, pady=14)
        self.pad.pack(fill="both", expand=True)

        self._boxes: dict[str, tuple[ttk.Combobox, tuple[str, ...]]] = {}
        self._section("section_gestures", first=True)
        for gesture in DEFAULT_ACTIONS:
            if gesture not in CONTINUOUS_DEFAULTS:
                self._action_row(gesture, DISCRETE)
        self._section("section_drags")
        for gesture in CONTINUOUS_DEFAULTS:
            self._action_row(gesture, CONTINUOUS)

        row = self._row(t["drag_threshold"])
        self.drag_var = tk.DoubleVar()
        ttk.Scale(row, variable=self.drag_var, from_=config.DRAG_MIN, to=config.DRAG_MAX,
                  orient="horizontal", length=round(180 * scale), style="Speed.Horizontal.TScale",
                  command=lambda _v: self._set("drag_threshold", round(self.drag_var.get(), 2))
                  ).pack(side=self.other)

        self._section("section_more")
        self._checks = {key: self._check(key) for key in ("show_hand", "scroll_mode")}

        buttons = tk.Frame(self.pad, bg=BG)
        buttons.pack(fill="x", pady=(14, 0))
        for key, command, color, side in (("close", win.destroy, PRIMARY, self.other),
                                          ("reset", self._reset, "#30363D", self.side)):
            tk.Button(buttons, text=t[key], command=command, font=(FONT, 10), fg="#FFFFFF", bg=color,
                      activebackground=color, activeforeground="#FFFFFF", relief="flat", bd=0,
                      padx=16, pady=5, cursor="hand2").pack(side=side)
        self._refresh()

        # Next to the main window, but never off the screen.
        win.update_idletasks()
        screen_w, screen_h = win32.screen_size()
        x = app.root.winfo_rootx() + app.root.winfo_width() + round(16 * scale)
        if x + win.winfo_reqwidth() > screen_w:
            x = max(0, app.root.winfo_rootx() - win.winfo_reqwidth() - round(16 * scale))
        y = min(app.root.winfo_y(), screen_h - win.winfo_reqheight() - round(80 * scale))
        win.geometry(f"+{x}+{max(0, y)}")

    def _section(self, key: str, first: bool = False) -> None:
        tk.Label(self.pad, text=self.app.t[key], font=(FONT, 11, "bold"), fg=TEXT, bg=BG,
                 anchor=self.anchor).pack(fill="x", pady=(0 if first else 12, 4))

    def _row(self, text: str) -> tk.Frame:
        row = tk.Frame(self.pad, bg=BG)
        row.pack(fill="x", pady=2)
        tk.Label(row, text=text, font=(FONT, 10), fg=TEXT, bg=BG).pack(side=self.side)
        tk.Frame(row, bg=BG, width=round(24 * self.app.scale)).pack(side=self.side)
        return row

    def _action_row(self, gesture: str, choices: tuple[str, ...]) -> None:
        t = self.app.t
        box = ttk.Combobox(self._row(t["gestures"][gesture]), values=[t["actions"][a] for a in choices],
                           state="readonly", width=30, font=(FONT, 10), height=len(choices),
                           justify="right" if self.app.rtl else "left")
        box.pack(side=self.other)
        # Scrolling over the window (by mouse or by gesture) must not remap anything.
        box.bind("<MouseWheel>", lambda _e: "break")
        box.bind("<<ComboboxSelected>>", lambda _e: self._pick(gesture))
        self._boxes[gesture] = (box, choices)

    def _check(self, key: str) -> tk.BooleanVar:
        var = tk.BooleanVar()
        row = tk.Frame(self.pad, bg=BG)
        row.pack(fill="x", pady=1)
        tk.Checkbutton(row, variable=var, command=lambda: self._set(key, var.get()), bg=BG, fg=TEXT,
                       activebackground=BG, activeforeground=TEXT, selectcolor=SURFACE, bd=0,
                       highlightthickness=0).pack(side=self.side)
        label = tk.Label(row, text=self.app.t[key], font=(FONT, 10), fg=TEXT, bg=BG)
        label.pack(side=self.side)
        label.bind("<Button-1>", lambda _e: (var.set(not var.get()), self._set(key, var.get())))
        return var

    def _pick(self, gesture: str) -> None:
        box, choices = self._boxes[gesture]
        box.selection_clear()
        self.app.settings["actions"][gesture] = choices[box.current()]
        self.app.settings_changed()

    def _set(self, key: str, value) -> None:
        if self.app.settings[key] != value:
            self.app.settings[key] = value
            self.app.settings_changed()

    def _reset(self) -> None:
        self.app.settings.update(config.gesture_defaults())
        self.app.settings_changed()
        self._refresh()

    def _refresh(self) -> None:
        settings = self.app.settings
        for gesture, (box, choices) in self._boxes.items():
            box.current(choices.index(settings["actions"][gesture]))
        self.drag_var.set(settings["drag_threshold"])
        for key, var in self._checks.items():
            var.set(settings[key])


# ----------------------------------------------------------------------------
# Main window
# ----------------------------------------------------------------------------
class App:
    def __init__(self) -> None:
        win32.enable_dpi_awareness()
        forced = os.environ.get("IMAA_LANG", "").lower()
        if forced in STRINGS:
            self.lang = forced
        else:
            self.lang = "ar" if win32.ui_language_is_arabic() else "en"
        self.t = STRINGS[self.lang]
        self.rtl = self.lang == "ar"

        self.root = tk.Tk()
        self.root.title(f"{self.t['title']}  {APP_VERSION}")
        self.root.configure(bg=BG)
        self.root.resizable(False, False)
        self._set_icon()
        self.scale = self.root.winfo_fpixels("1i") / 96.0

        self.model_path = find_model()
        self.settings = config.load()
        self.settings_window: Optional[SettingsWindow] = None
        self.engine: Optional[Engine] = None
        self._toggle_requested = False
        self._last_hand_seen = 0.0

        self._build_ui()
        screen_w, screen_h = win32.screen_size()
        self.cursor_overlay = CursorOverlay(self.root, self.scale)
        self.rocker_overlay = RockerOverlay(self.root, self.scale, screen_h)
        self.hand_overlay = HandOverlay(self.root, self.scale, screen_w, screen_h)

        self.hotkey = win32.GlobalHotkey(HOTKEY_VK, self._request_toggle)
        self.hotkey.start()
        self.root.after(500, self._check_hotkey)

        self.root.protocol("WM_DELETE_WINDOW", self.quit)
        self.root.after(16, self._tick)

    # ---- UI -----------------------------------------------------------
    def _set_icon(self) -> None:
        icon = os.path.join(getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__))), "imaa.ico")
        if not os.path.isfile(icon):
            icon = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "assets", "imaa.ico")
        if os.path.isfile(icon):
            try:
                self.root.iconbitmap(default=icon)
            except tk.TclError:
                pass

    def _build_ui(self) -> None:
        t = self.t
        anchor = "e" if self.rtl else "w"
        justify = "right" if self.rtl else "left"
        side = "right" if self.rtl else "left"
        other = "left" if self.rtl else "right"
        font = FONT

        style = ttk.Style(self.root)
        style.theme_use("clam")
        style.configure("TCombobox", fieldbackground=SURFACE, background=SURFACE, foreground=TEXT,
                        arrowcolor=TEXT, bordercolor="#30363D")
        style.map("TCombobox", fieldbackground=[("readonly", SURFACE)], foreground=[("readonly", TEXT)],
                  selectbackground=[("readonly", SURFACE)], selectforeground=[("readonly", TEXT)])
        for option, value in (("background", SURFACE), ("foreground", TEXT),
                              ("selectBackground", PRIMARY), ("selectForeground", "#FFFFFF"),
                              ("font", (FONT, 10)), ("justify", justify)):
            self.root.option_add(f"*TCombobox*Listbox.{option}", value)

        pad = tk.Frame(self.root, bg=BG, padx=22, pady=18)
        pad.pack(fill="both", expand=True)

        tk.Label(pad, text=t["title"], font=(font, 20, "bold"), fg=TEXT, bg=BG, anchor=anchor).pack(fill="x")
        tk.Label(pad, text=t["subtitle"], font=(font, 10), fg=MUTED, bg=BG, anchor=anchor).pack(fill="x", pady=(0, 14))

        row = tk.Frame(pad, bg=BG)
        row.pack(fill="x")
        tk.Label(row, text=t["camera"], font=(font, 10), fg=TEXT, bg=BG).pack(side=side)
        self.camera_var = tk.StringVar(value=str(self.settings["camera"]))
        cam = ttk.Combobox(row, textvariable=self.camera_var, values=["0", "1", "2", "3"],
                           width=4, state="readonly", font=(font, 10))
        cam.pack(side=side, padx=8)
        self.camera_box = cam

        self.button = tk.Button(row, text=t["start"], command=self.toggle, font=(font, 11, "bold"),
                                fg="#FFFFFF", bg=PRIMARY, activebackground="#388BFD",
                                activeforeground="#FFFFFF", relief="flat", bd=0, padx=22, pady=6,
                                cursor="hand2")
        self.button.pack(side=other)
        tk.Button(row, text=t["settings"], command=self.open_settings, font=(font, 10), fg=TEXT,
                  bg="#21262D", activebackground="#30363D", activeforeground=TEXT, relief="flat",
                  bd=0, padx=14, pady=7, cursor="hand2").pack(side=other, padx=8)

        speed_row = tk.Frame(pad, bg=BG)
        speed_row.pack(fill="x", pady=(12, 0))
        tk.Label(speed_row, text=t["speed"], font=(font, 10), fg=TEXT, bg=BG).pack(side=side)
        self.speed_var = tk.DoubleVar(value=self.settings["speed"])
        style.configure("Speed.Horizontal.TScale", background=PRIMARY, troughcolor="#30363D",
                        bordercolor=BG, lightcolor=PRIMARY, darkcolor=PRIMARY, gripcount=0)
        style.map("Speed.Horizontal.TScale", background=[("active", "#388BFD")])
        ttk.Scale(speed_row, variable=self.speed_var, from_=config.SPEED_MIN, to=config.SPEED_MAX,
                  orient="horizontal", command=self._on_speed, length=round(200 * self.scale),
                  style="Speed.Horizontal.TScale").pack(side=side, padx=8)
        self.speed_label = tk.Label(speed_row, text=f"{self.settings['speed']:.1f}×", font=("Consolas", 10),
                                    fg=TEXT, bg=BG, width=4)
        self.speed_label.pack(side=side)

        self.status_var = tk.StringVar(value=t["stopped"] if self.model_path else t["no_model"])
        self.status = tk.Label(pad, textvariable=self.status_var, font=(font, 10), fg=MUTED, bg=BG,
                               anchor=anchor, justify=justify, wraplength=round(380 * self.root.winfo_fpixels("1i") / 96))
        self.status.pack(fill="x", pady=(12, 12))

        card = tk.Frame(pad, bg=SURFACE, padx=14, pady=12)
        card.pack(fill="x")
        tk.Label(card, text=t["guide_title"], font=(font, 11, "bold"), fg=TEXT, bg=SURFACE,
                 anchor=anchor).pack(fill="x", pady=(0, 6))
        for icon, text in t["guide"]:
            line = tk.Frame(card, bg=SURFACE)
            line.pack(fill="x", pady=2)
            tk.Label(line, text=icon, font=("Segoe UI Emoji", 12), fg=TEXT, bg=SURFACE, width=2).pack(side=side)
            tk.Label(line, text=text, font=(font, 10), fg=TEXT, bg=SURFACE, anchor=anchor,
                     justify=justify).pack(side=side, fill="x", expand=True, padx=6)

        # Text and shortcut in separate labels so Latin keys don't upset RTL ordering.
        hk = tk.Frame(pad, bg=BG)
        hk.pack(fill="x", pady=(12, 0))
        self.hotkey_var = tk.StringVar(value=t["hotkey"])
        tk.Label(hk, textvariable=self.hotkey_var, font=(font, 9), fg=MUTED, bg=BG).pack(side=side)
        tk.Label(hk, text="Ctrl+Alt+G", font=("Consolas", 9, "bold"), fg=TEXT, bg=BG).pack(side=side, padx=4)

        if not self.model_path:
            self.button.configure(state="disabled")

    def _on_speed(self, _value: str) -> None:
        speed = round(self.speed_var.get(), 1)
        self.speed_label.configure(text=f"{speed:.1f}×")
        if speed != self.settings["speed"]:
            self.settings["speed"] = speed
            self.settings_changed()

    def settings_changed(self) -> None:
        config.save(self.settings)
        if self.engine:
            self.engine.apply_settings(self.settings)

    def open_settings(self) -> None:
        if self.settings_window is not None and self.settings_window.win.winfo_exists():
            self.settings_window.win.lift()
            self.settings_window.win.focus_force()
        else:
            self.settings_window = SettingsWindow(self)

    def _set_status(self, text: str, color: str = MUTED) -> None:
        if self.status_var.get() != text:
            self.status_var.set(text)
        self.status.configure(fg=color)

    # ---- control --------------------------------------------------------
    def _request_toggle(self) -> None:
        # Called on the hotkey thread; Tk must only be touched from the UI thread.
        self._toggle_requested = True

    def _check_hotkey(self) -> None:
        if not self.hotkey.registered:
            self.hotkey_var.set(self.t["hotkey_busy"])

    def toggle(self) -> None:
        if self.engine and self.engine.is_alive():
            self.stop()
        else:
            self.start()

    def start(self) -> None:
        if not self.model_path:
            return
        self.settings["camera"] = int(self.camera_var.get())
        config.save(self.settings)
        self.engine = Engine(self.model_path, self.settings)
        self.engine.start()
        self.button.configure(text=self.t["stop"], bg=DANGER, activebackground="#F85149")
        self.camera_box.configure(state="disabled")
        self._set_status(self.t["starting"])

    def stop(self) -> None:
        if self.engine:
            self.engine.stop()
            # Wait briefly so the camera is released before a quick restart.
            self.engine.join(timeout=1.5)
            self.engine = None
        self._reset_controls()
        self._set_status(self.t["stopped"])

    def _reset_controls(self) -> None:
        self.button.configure(text=self.t["start"], bg=PRIMARY, activebackground="#388BFD")
        self.camera_box.configure(state="readonly")
        self.cursor_overlay.hide()
        self.rocker_overlay.set_state(RockerState.INACTIVE)
        self.hand_overlay.hide()

    def _tick(self) -> None:
        if self._toggle_requested:
            self._toggle_requested = False
            self.toggle()

        eng = self.engine
        if eng is not None:
            if eng.status == "running" and eng.is_alive():
                self._set_status(self.t["running"], "#3FB950")
                cur = eng.cursor
                now = time.monotonic()
                if cur is not None:
                    self._last_hand_seen = now
                    self.cursor_overlay.update(*cur)
                elif now - self._last_hand_seen > OVERLAY_HIDE_DELAY_S:
                    self.cursor_overlay.hide()
                self.rocker_overlay.set_state(eng.rocker)
                if self.settings["show_hand"]:
                    self.hand_overlay.update(eng.hand, now)
                else:
                    self.hand_overlay.hide()
            elif eng.status in ("no_camera", "error") or not eng.is_alive():
                if eng.status == "no_camera":
                    self._set_status(self.t["no_camera"].format(idx=eng.camera_index), DANGER)
                elif eng.status == "error":
                    self._set_status(self.t["error"].format(msg=eng.error), DANGER)
                self._reset_controls()
                self.engine = None
        self.root.after(16, self._tick)

    def quit(self) -> None:
        if self.engine:
            self.engine.stop()
            self.engine.join(timeout=2)
        self.hotkey.stop()
        self.root.destroy()

    def run(self) -> None:
        self.root.mainloop()


def main() -> None:
    App().run()
