"""User settings, stored in %APPDATA%\\Imaa\\settings.json.

Unknown or invalid values fall back to their defaults one by one, so a file
from another version (or edited by hand) never stops the app from starting.
"""

from __future__ import annotations

import json
import os

from .actions import CONTINUOUS, CONTINUOUS_DEFAULTS, DEFAULT_ACTIONS, DISCRETE
from .gesture_detector import DEFAULT_DRAG_ACTIVATION

PATH = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "Imaa", "settings.json")

SPEED_MIN, SPEED_MAX = 0.5, 2.0              # pointer speed multiplier
DRAG_MIN, DRAG_MAX = 0.2, 0.8                # drag threshold, palm lengths


def defaults() -> dict:
    return {"camera": 0, "speed": 1.0, **gesture_defaults()}


def gesture_defaults() -> dict:
    """What the Settings window's reset button restores."""
    return {"drag_threshold": DEFAULT_DRAG_ACTIVATION, "show_hand": True, "scroll_mode": True,
            "actions": dict(DEFAULT_ACTIONS)}


def _is_number(value) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and value == value


def load(path: str = PATH) -> dict:
    settings = defaults()
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError):
        return settings
    if not isinstance(data, dict):
        return settings
    if data.get("camera") in (0, 1, 2, 3) and _is_number(data["camera"]):
        settings["camera"] = int(data["camera"])
    for key, low, high in (("speed", SPEED_MIN, SPEED_MAX), ("drag_threshold", DRAG_MIN, DRAG_MAX)):
        if _is_number(data.get(key)):
            settings[key] = min(max(float(data[key]), low), high)
    for key in ("show_hand", "scroll_mode"):
        if isinstance(data.get(key), bool):
            settings[key] = data[key]
    actions = data.get("actions")
    if isinstance(actions, dict):
        for gesture in DEFAULT_ACTIONS:
            allowed = CONTINUOUS if gesture in CONTINUOUS_DEFAULTS else DISCRETE
            if actions.get(gesture) in allowed:
                settings["actions"][gesture] = actions[gesture]
    return settings


def save(settings: dict, path: str = PATH) -> None:
    try:
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            json.dump(settings, f)
    except OSError:
        pass
