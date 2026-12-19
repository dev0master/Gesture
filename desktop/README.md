# Imaa for Windows

Desktop port of the Android app: the same gesture detector (`imaa/gesture_detector.py`
is a direct port of `GestureDetector.kt`, same thresholds and timings), driven by the
webcam and mapped to mouse and keyboard input.

| Gesture | Android | Windows |
|---|---|---|
| Point and move the hand | cursor dot | mouse pointer (relative, like a touchpad) + cursor dot |
| Pinch | tap | left click |
| Hold pinch ≥ 0.6 s | long press | right click |
| ✌️ then ☝️ / ✊ | continuous swipe | continuous mouse wheel |
| 🤙 pinky held 1 s | Back | Browser Back key |

`Ctrl+Alt+G` toggles start/stop system-wide.

### Pointer model (`imaa/pointer.py`)
Desktop-only; the Android app keeps absolute fingertip mapping.
- Tracks the **index knuckle** (landmark 5), which stays put while pinching, so clicks don't drag the pointer.
- **Relative motion in palm lengths**: identical hand motion gives identical pointer travel at any distance. The pointer resumes from its current position when the hand returns.
- **One Euro filter + dead band** (a fraction of palm size with a 4 px floor) to stop resting jitter; speed-based acceleration (0.4x slow to 2.2x fast).
- **Click lock**: freezes once the fingers start closing, rewinds to the last open-hand position on press, and holds 250 ms after release. Clicks land on the frozen pointer.
- A separate thread glides the real pointer toward the target at 144 Hz.
- Settings (camera, speed) are saved in `%APPDATA%\Imaa\settings.json`.

Tests: `python -m unittest discover -s tests` (from `desktop/`) simulate a 21-point hand with camera noise and check click drift, distance invariance and jitter.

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
