"""Thin ctypes wrappers around the Win32 calls Imaa needs.

No third-party input library: SendInput / SetCursorPos are enough and keep
the executable small.
"""

from __future__ import annotations

import ctypes
import sys
import threading
from ctypes import wintypes
from typing import Callable

user32 = ctypes.WinDLL("user32", use_last_error=True)
kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

# ---- constants ----
INPUT_MOUSE = 0
INPUT_KEYBOARD = 1
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x1000
KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002

VK_TAB, VK_LEFT, VK_RIGHT, VK_SNAPSHOT, VK_LWIN = 0x09, 0x25, 0x27, 0x2C, 0x5B
# Keys that need the "extended" flag (otherwise e.g. arrows act as the numpad).
EXTENDED_KEYS = {VK_LEFT, VK_RIGHT, VK_SNAPSHOT, VK_LWIN, *range(0xA6, 0xB8)}

# Windows 11 split notifications (Win+N) from quick settings (Win+A); on
# Windows 10 both live in the action center (Win+A).
_NOTIFICATIONS_KEY = ord("N") if sys.getwindowsversion().build >= 22000 else ord("A")

# Action name -> key combination.
SYSTEM_KEYS = {
    "back": (0xA6,),                    # Browser Back: browsers, Explorer, Settings
    "show_desktop": (VK_LWIN, ord("D")),
    "task_view": (VK_LWIN, VK_TAB),
    "notifications": (VK_LWIN, _NOTIFICATIONS_KEY),
    "quick_settings": (VK_LWIN, ord("A")),
    "start_menu": (VK_LWIN,),
    "screenshot": (VK_LWIN, VK_SNAPSHOT),   # saved to Pictures\Screenshots
    "play_pause": (0xB3,),
    "next_track": (0xB0,),
    "prev_track": (0xB1,),
    "volume_up": (0xAF,),
    "volume_down": (0xAE,),
    # Windows has no global fast-forward key; nearly every player (and photo or
    # slide viewer) uses the arrows.
    "seek_forward": (VK_RIGHT,),
    "seek_back": (VK_LEFT,),
}

GWL_EXSTYLE = -20
WS_EX_LAYERED = 0x00080000
WS_EX_TRANSPARENT = 0x00000020
WS_EX_TOOLWINDOW = 0x00000080
WS_EX_NOACTIVATE = 0x08000000
WS_EX_TOPMOST = 0x00000008

MOD_ALT = 0x0001
MOD_CONTROL = 0x0002
MOD_NOREPEAT = 0x4000
WM_HOTKEY = 0x0312
WM_QUIT = 0x0012

ULONG_PTR = ctypes.c_size_t


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD),
                ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD), ("wParamH", wintypes.WORD)]


class _INPUTUNION(ctypes.Union):
    _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]


class INPUT(ctypes.Structure):
    _fields_ = [("type", wintypes.DWORD), ("u", _INPUTUNION)]


user32.SendInput.argtypes = (wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int)
user32.SendInput.restype = wintypes.UINT
user32.GetWindowLongW.argtypes = (wintypes.HWND, ctypes.c_int)
user32.GetWindowLongW.restype = wintypes.LONG
user32.SetWindowLongW.argtypes = (wintypes.HWND, ctypes.c_int, wintypes.LONG)
user32.SetWindowLongW.restype = wintypes.LONG
user32.GetParent.argtypes = (wintypes.HWND,)
user32.GetParent.restype = wintypes.HWND


def _send(*inputs: INPUT) -> None:
    arr = (INPUT * len(inputs))(*inputs)
    user32.SendInput(len(inputs), arr, ctypes.sizeof(INPUT))


def _mouse(flags: int, data: int = 0) -> INPUT:
    return INPUT(type=INPUT_MOUSE, u=_INPUTUNION(mi=MOUSEINPUT(0, 0, ctypes.c_ulong(data & 0xFFFFFFFF).value, flags, 0, 0)))


def _key(vk: int, up: bool = False) -> INPUT:
    flags = (KEYEVENTF_KEYUP if up else 0) | (KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_KEYS else 0)
    return INPUT(type=INPUT_KEYBOARD, u=_INPUTUNION(ki=KEYBDINPUT(vk, 0, flags, 0, 0)))


# ---- public API ----
def enable_dpi_awareness() -> None:
    """Work in physical pixels so SetCursorPos matches the real screen."""
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)  # per-monitor
    except Exception:
        try:
            user32.SetProcessDPIAware()
        except Exception:
            pass


def screen_size() -> tuple[int, int]:
    return user32.GetSystemMetrics(0), user32.GetSystemMetrics(1)


def move_cursor(x: int, y: int) -> None:
    user32.SetCursorPos(int(x), int(y))


def cursor_pos() -> tuple[int, int]:
    pt = wintypes.POINT()
    user32.GetCursorPos(ctypes.byref(pt))
    return pt.x, pt.y


def left_click(x: int, y: int) -> None:
    move_cursor(x, y)
    _send(_mouse(MOUSEEVENTF_LEFTDOWN), _mouse(MOUSEEVENTF_LEFTUP))


def right_click(x: int, y: int) -> None:
    move_cursor(x, y)
    _send(_mouse(MOUSEEVENTF_RIGHTDOWN), _mouse(MOUSEEVENTF_RIGHTUP))


def double_click(x: int, y: int) -> None:
    left_click(x, y)
    left_click(x, y)


def wheel(delta: int, horizontal: bool = False) -> None:
    """Vertical: positive = wheel up (content moves down). Horizontal:
    positive = scroll right (content moves left)."""
    _send(_mouse(MOUSEEVENTF_HWHEEL if horizontal else MOUSEEVENTF_WHEEL, delta))


def system_action(name: str) -> None:
    """Run one of SYSTEM_KEYS, or "lock_screen" (Win+L can't be simulated)."""
    if name == "lock_screen":
        user32.LockWorkStation()
        return
    keys = SYSTEM_KEYS[name]
    _send(*(_key(k) for k in keys), *(_key(k, up=True) for k in reversed(keys)))


def make_click_through(tk_widget) -> None:
    """Make a Tk toplevel ignore the mouse, stay on top, and never take focus."""
    hwnd = user32.GetParent(tk_widget.winfo_id()) or tk_widget.winfo_id()
    style = user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
    style |= WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TOPMOST
    user32.SetWindowLongW(hwnd, GWL_EXSTYLE, style)


def ui_language_is_arabic() -> bool:
    try:
        return (kernel32.GetUserDefaultUILanguage() & 0x3FF) == 0x01
    except Exception:
        return False


class GlobalHotkey:
    """Registers Ctrl+Alt+<key> system-wide and calls ``callback`` on its own thread."""

    def __init__(self, vk: int, callback: Callable[[], None]) -> None:
        self._vk = vk
        self._callback = callback
        self._thread_id = 0
        self._thread = threading.Thread(target=self._run, name="imaa-hotkey", daemon=True)
        self.registered = False

    def start(self) -> None:
        self._thread.start()

    def _run(self) -> None:
        self._thread_id = kernel32.GetCurrentThreadId()
        if not user32.RegisterHotKey(None, 1, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, self._vk):
            return
        self.registered = True
        msg = wintypes.MSG()
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            if msg.message == WM_HOTKEY:
                try:
                    self._callback()
                except Exception:
                    pass
        user32.UnregisterHotKey(None, 1)

    def stop(self) -> None:
        if self._thread_id:
            user32.PostThreadMessageW(self._thread_id, WM_QUIT, 0, 0)
