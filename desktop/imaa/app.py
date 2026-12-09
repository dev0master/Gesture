"""Imaa for Windows: control your PC with hand gestures from the webcam.

Pipeline (mirrors the Android app):
  webcam frame -> MediaPipe HandLandmarker -> GestureDetector -> Win32 input
                                                   \\-> cursor dot + rocker overlays
"""

from __future__ import annotations

import json
import os
import sys
import threading
import time
import tkinter as tk
import types
from tkinter import ttk
from typing import Optional

from . import win32
from .gesture_detector import (Back, CursorState, Direction, GestureDetector, LongPress,
                               RockerState, ScrollStart, ScrollStop, Tap)
from .pointer import PointerController

APP_VERSION = "0.1.1"
MODEL_NAME = "hand_landmarker.task"

# Pointer glide: updates per second and fraction of the remaining distance
# covered each update (higher = snappier, lower = silkier).
MOVER_HZ = 144
MOVER_EASING = 0.35
# Before a pinch counts as a click, the index knuckle must have stayed within
# this fraction of the hand's size for a quarter second.
CLICK_STILLNESS = 0.25
# Pointer speed slider range (multiplier on the base gain).
SPEED_MIN, SPEED_MAX = 0.5, 2.0
# Continuous scroll speed (wheel units per tick, tick length in seconds).
SCROLL_STEP = 30
SCROLL_TICK_S = 0.075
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
        "guide_title": "Gestures",
        "guide": [
            ("☝", "Point with your index finger and move your hand"),
            ("✋", "Hide your hand to reposition, like lifting a mouse"),
            ("👌", "Hold still, then pinch thumb + index: click"),
            ("👌", "Hold the pinch ~0.6 s: right-click"),
            ("✌", "Victory sign: enter scroll mode"),
            ("☝", "Then point: scroll down"),
            ("✊", "Then fist: scroll up"),
            ("🤙", "Pinky only, hold 1 s: Back"),
        ],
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
        "guide_title": "الإيماءات",
        "guide": [
            ("☝", "أشِر بالسبابة وحرّك يدك لتحريك المؤشر"),
            ("✋", "أخفِ يدك لتعيد تموضعها، مثل رفع الماوس"),
            ("👌", "ثبّت يدك ثم اقرص الإبهام مع السبابة: نقرة"),
            ("👌", "أبقِ القرصة نحو نصف ثانية: نقرة يمين"),
            ("✌", "علامة النصر: وضع التمرير"),
            ("☝", "ثم أشِر بالسبابة: تمرير للأسفل"),
            ("✊", "ثم اقبض يدك: تمرير للأعلى"),
            ("🤙", "الخنصر وحده لمدة ثانية: رجوع"),
        ],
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
        os.path.join(here, "..", "..", "app", "src", "main", "assets", MODEL_NAME),
    ]
    for path in candidates:
        if os.path.isfile(path):
            return os.path.abspath(path)
    return None


SETTINGS_PATH = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "Imaa", "settings.json")
DEFAULT_SETTINGS = {"camera": 0, "speed": 1.0}


def load_settings() -> dict:
    settings = dict(DEFAULT_SETTINGS)
    try:
        with open(SETTINGS_PATH, encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data.get("camera"), int) and 0 <= data["camera"] <= 3:
            settings["camera"] = data["camera"]
        if isinstance(data.get("speed"), (int, float)):
            settings["speed"] = min(max(float(data["speed"]), SPEED_MIN), SPEED_MAX)
    except (OSError, ValueError):
        pass
    return settings


def save_settings(settings: dict) -> None:
    try:
        os.makedirs(os.path.dirname(SETTINGS_PATH), exist_ok=True)
        with open(SETTINGS_PATH, "w", encoding="utf-8") as f:
            json.dump(settings, f)
    except OSError:
        pass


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
# Continuous scroll
# ----------------------------------------------------------------------------
class Scroller:
    def __init__(self) -> None:
        self._delta = 0
        self._lock = threading.Lock()
        self._wake = threading.Event()
        self._quit = False
        threading.Thread(target=self._run, name="imaa-scroll", daemon=True).start()

    def start(self, direction: Direction) -> None:
        # Android "ScrollUp" swipes the finger upward, which moves the page
        # content up (reveals what's below). On a PC that is wheel-down.
        with self._lock:
            self._delta = -SCROLL_STEP if direction == Direction.UP else SCROLL_STEP
        self._wake.set()

    def stop(self) -> None:
        with self._lock:
            self._delta = 0

    def close(self) -> None:
        self._quit = True
        self.stop()
        self._wake.set()

    def _run(self) -> None:
        while not self._quit:
            with self._lock:
                delta = self._delta
            if delta == 0:
                self._wake.wait()
                self._wake.clear()
                continue
            win32.wheel(delta)
            time.sleep(SCROLL_TICK_S)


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
    def __init__(self, camera_index: int, model_path: str, speed: float = 1.0) -> None:
        super().__init__(name="imaa-engine", daemon=True)
        self.camera_index = camera_index
        self.model_path = model_path
        self._stop_event = threading.Event()
        self.status: str = "starting"
        self.error: str = ""
        # Latest state for the UI thread (screen pixels).
        self.cursor: Optional[tuple[int, int, bool]] = None
        self.rocker: RockerState = RockerState.INACTIVE
        screen_w, screen_h = win32.screen_size()
        self.pointer = PointerController(screen_w, screen_h, speed)
        self._mover = CursorMover()
        self._scroller = Scroller()

    def set_speed(self, speed: float) -> None:
        self.pointer.speed = speed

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

        # Click gating watches the index knuckle (still while pinching) and
        # scales its stillness threshold with hand size (same near or far).
        detector = GestureDetector(pointer_landmark=5, stability_relative=CLICK_STILLNESS)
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
                frame_result = detector.process(hand, now)
                self._apply(hand, w / h, frame_result.cursor, frame_result.event, now)
                self.rocker = detector.rocker_state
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

        if event is None:
            return
        # Click exactly where the (frozen) pointer is, not where the fingertip went.
        if isinstance(event, Tap):
            win32.left_click(*self._mover.snap())
        elif isinstance(event, LongPress):
            win32.right_click(*self._mover.snap())
        elif isinstance(event, ScrollStart):
            self._scroller.start(event.direction)
        elif isinstance(event, ScrollStop):
            self._scroller.stop()
        elif isinstance(event, Back):
            win32.browser_back()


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
        self.settings = load_settings()
        self.engine: Optional[Engine] = None
        self._toggle_requested = False
        self._last_hand_seen = 0.0

        self._build_ui()
        screen_w, screen_h = win32.screen_size()
        self.cursor_overlay = CursorOverlay(self.root, self.scale)
        self.rocker_overlay = RockerOverlay(self.root, self.scale, screen_h)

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
        font = "Segoe UI"

        style = ttk.Style(self.root)
        style.theme_use("clam")
        style.configure("TCombobox", fieldbackground=SURFACE, background=SURFACE, foreground=TEXT,
                        arrowcolor=TEXT, bordercolor="#30363D")
        style.map("TCombobox", fieldbackground=[("readonly", SURFACE)], foreground=[("readonly", TEXT)])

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

        speed_row = tk.Frame(pad, bg=BG)
        speed_row.pack(fill="x", pady=(12, 0))
        tk.Label(speed_row, text=t["speed"], font=(font, 10), fg=TEXT, bg=BG).pack(side=side)
        self.speed_var = tk.DoubleVar(value=self.settings["speed"])
        style.configure("Speed.Horizontal.TScale", background=PRIMARY, troughcolor="#30363D",
                        bordercolor=BG, lightcolor=PRIMARY, darkcolor=PRIMARY, gripcount=0)
        style.map("Speed.Horizontal.TScale", background=[("active", "#388BFD")])
        ttk.Scale(speed_row, variable=self.speed_var, from_=SPEED_MIN, to=SPEED_MAX,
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
        if self.engine:
            self.engine.set_speed(speed)
        if speed != self.settings["speed"]:
            self.settings["speed"] = speed
            save_settings(self.settings)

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
        save_settings(self.settings)
        self.engine = Engine(self.settings["camera"], self.model_path, self.speed_var.get())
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
