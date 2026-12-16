# PyInstaller spec for Imaa.exe — run via build.ps1.
# Kept lean: one-file, windowed, no matplotlib/sounddevice/ffmpeg.
import os
from PyInstaller.utils.hooks import collect_dynamic_libs

here = os.path.abspath(SPECPATH)

a = Analysis(
    [os.path.join(here, "imaa_desktop.py")],
    pathex=[here],
    binaries=collect_dynamic_libs("mediapipe"),
    datas=[
        (os.path.join(here, "hand_landmarker.task"), "."),
        (os.path.join(here, "assets", "imaa.ico"), "."),
    ],
    hiddenimports=[],
    excludes=[
        "matplotlib", "sounddevice", "PIL", "IPython", "pytest",
        "mediapipe.tasks.python.test", "mediapipe.model_maker",
        "unittest", "pydoc", "xmlrpc", "lib2to3",
    ],
    noarchive=False,
)

# OpenCV's FFmpeg plugin (~28 MB) is only needed to decode video files;
# webcams are read through DirectShow / Media Foundation.
a.binaries = [b for b in a.binaries if "opencv_videoio_ffmpeg" not in b[0].lower()]

pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name="Imaa",
    icon=os.path.join(here, "assets", "imaa.ico"),
    console=False,
    debug=False,
    strip=False,
    upx=False,
    version=os.path.join(here, "version_info.txt") if os.path.exists(os.path.join(here, "version_info.txt")) else None,
)
