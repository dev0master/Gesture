# Imaa for Windows

Desktop version of the Android app: the same gestures, driven by the webcam and mapped
to mouse and keyboard input.

| Gesture | Default action |
|---|---|
| Point and move the hand | mouse pointer (relative, like a touchpad) + cursor dot |
| Pinch thumb + index | left click |
| Hold that pinch ≥ 0.6 s | right click |
| Pinch thumb + index, drag up/down | volume |
| Pinch thumb + index, drag left/right | Left/Right arrow keys (seek, next photo or slide) |
| Pinch thumb + middle | nothing (assign it in Settings, e.g. double-click) |
| Pinch thumb + middle, drag left/right | continuous horizontal wheel |
| ☝️ quick flick up / ✌️ quick flick down | 5 wheel notches down / up |
| ✌️ held still 0.3 s, then ☝️ / ✊ | continuous wheel down / up (desktop only) |
| 🤙 pinky held 0.8 s | Browser Back key |

Everything except pointing can be remapped in the Settings window.

### Code map
- `imaa/gesture_detector.py`: landmarks → gesture events. Same states and timings as `GestureDetector.kt`; drag and flick distances are in palm lengths rather than fractions of the image, so they feel the same near and far. Its docstring lists the other differences.
- `imaa/actions.py`: gesture events → actions, plus the scroll thread.
- `imaa/pointer.py`: landmarks → pointer position.
- `imaa/win32.py`: mouse, wheel and key input.
- `imaa/settings.py`: load, validate and save settings.
- `imaa/app.py`: camera loop, overlays and windows.

`Ctrl+Alt+G` toggles start/stop system-wide.

### Pointer model (`imaa/pointer.py`)
Same model as Android's `PointerController.kt`, plus the flick rule.
- Tracks the **index knuckle** (landmark 5), which stays put while pinching, so clicks don't drag the pointer.
- **Relative motion in palm lengths**: identical hand motion gives identical pointer travel at any distance. The pointer resumes from its current position when the hand returns.
- **One Euro filter + dead band** (a fraction of palm size with a 4 px floor) to stop resting jitter; speed-based acceleration (0.4x slow to 2.2x fast).
- **Click lock**: freezes once the fingers start closing, rewinds to the last open-hand position on press, and holds 250 ms after release. Clicks land on the frozen pointer.
- A separate thread glides the real pointer toward the target at 144 Hz.
- **Flick undo**: a flick scrolls what was under the pointer before it, so the pointer returns there and ignores the hand until it comes back (1 s at most).
- Settings are saved in `%APPDATA%\Imaa\settings.json`.

Tests: `python -m unittest discover -s tests` (from `desktop/`). `test_pointer.py` simulates a 21-point hand with camera noise and checks click drift, distance invariance and jitter; `test_gestures.py` covers gestures, actions and settings.

## Run from source
```powershell
py -3.12 -m venv .venv
.venv\Scripts\pip install --no-deps mediapipe==1.3.0
.venv\Scripts\pip install numpy==2.5.5 opencv-python-headless==5.1.0.95 certifi==2026.11.20
.venv\Scripts\python imaa_desktop.py
```
The model is read from `app/src/main/assets/models/hand_landmarker.task`.

## Build `Imaa.exe`
```powershell
powershell -ExecutionPolicy Bypass -File desktop\build.ps1 -Version 0.1.0
```
Output: `desktop\dist\Imaa.exe` (one file, ~80 MB: OpenCV + the MediaPipe runtime are
most of it). The script ends with `Imaa.exe --selftest`, which loads the bundled model
and runs a detection, so a broken package fails the build.

Releases are built by `.github/workflows/release.yml` when a `v*` tag is pushed.
