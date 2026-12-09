# Imaa for Windows

Desktop port of the Android app: the same gesture detector (`imaa/gesture_detector.py`
is a direct port of `GestureDetector.kt`, same thresholds and timings), driven by the
webcam and mapped to mouse and keyboard input.

| Gesture | Android | Windows |
|---|---|---|
| Move index finger | cursor dot | mouse pointer + cursor dot |
| Pinch | tap | left click |
| Hold pinch ≥ 0.6 s | long press | right click |
| ✌️ then ☝️ / ✊ | continuous swipe | continuous mouse wheel |
| 🤙 pinky held 1 s | Back | Browser Back key |

`Ctrl+Alt+G` toggles start/stop system-wide.

## Run from source
```powershell
py -3.12 -m venv .venv
.venv\Scripts\pip install --no-deps mediapipe==1.3.0
.venv\Scripts\pip install numpy==2.5.5 opencv-python-headless==5.1.0.95 certifi==2026.11.20
.venv\Scripts\python imaa_desktop.py
```
The model is read from `app/src/main/assets/hand_landmarker.task`.

## Build `Imaa.exe`
```powershell
powershell -ExecutionPolicy Bypass -File desktop\build.ps1 -Version 0.1.0
```
Output: `desktop\dist\Imaa.exe` (one file, ~80 MB: OpenCV + the MediaPipe runtime are
most of it). The script ends with `Imaa.exe --selftest`, which loads the bundled model
and runs a detection, so a broken package fails the build.

Releases are built by `.github/workflows/release.yml` when a `v*` tag is pushed.
