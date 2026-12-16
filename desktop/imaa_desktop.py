"""Entry point for Imaa on Windows (also the PyInstaller script).

``Imaa.exe --selftest <report-file>`` loads the bundled model, runs one
detection on a blank frame and writes "OK" (or the error) to the report file,
then exits. The release build runs it to make sure the packaged exe works.
"""

import sys


def _selftest(report: str) -> int:
    try:
        import numpy as np
        import cv2  # noqa: F401  (camera backend must be importable)
        from imaa.app import _import_mediapipe, find_model

        model = find_model()
        if not model:
            raise RuntimeError("hand_landmarker.task not bundled")
        mp, BaseOptions, vision = _import_mediapipe()
        with open(model, "rb") as f:
            options = vision.HandLandmarkerOptions(
                base_options=BaseOptions(model_asset_buffer=f.read()),
                running_mode=vision.RunningMode.VIDEO,
                num_hands=1,
            )
        landmarker = vision.HandLandmarker.create_from_options(options)
        frame = np.zeros((480, 640, 3), dtype=np.uint8)
        landmarker.detect_for_video(mp.Image(image_format=mp.ImageFormat.SRGB, data=frame), 1)
        landmarker.close()
        message, code = "OK", 0
    except Exception as exc:  # report, don't crash silently in a windowed exe
        message, code = f"FAIL: {exc!r}", 1
    with open(report, "w", encoding="utf-8") as out:
        out.write(message + "\n")
    return code


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--selftest":
        sys.exit(_selftest(sys.argv[2]))
    from imaa.app import main

    main()
