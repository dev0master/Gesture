# Builds dist\Imaa.exe (Windows, Python 3.12).
#   powershell -ExecutionPolicy Bypass -File desktop\build.ps1 [-Version 0.1.0]
param([string]$Version = "0.1.0")
$ErrorActionPreference = "Stop"
# Work from the script folder, and restore the caller's folder when done.
Push-Location $PSScriptRoot
try {

$python = if ($env:PYTHON) { $env:PYTHON } else { "py -3.12" }
if (-not (Test-Path ".venv-build")) { Invoke-Expression "$python -m venv .venv-build" }
$py = ".\.venv-build\Scripts\python.exe"
& $py -m pip install --upgrade pip --quiet
# --no-deps: skip mediapipe's heavy extras (matplotlib, opencv-contrib, sounddevice).
& $py -m pip install --no-deps --quiet "mediapipe==1.3.0"
& $py -m pip install --quiet numpy==2.5.5 opencv-python-headless==5.1.0.95 certifi==2026.11.20 -r requirements-build.txt
if ($LASTEXITCODE -ne 0) { throw "pip install failed" }

# Hand model: reuse the Android asset if present, else download and verify.
$model = "hand_landmarker.task"
$sha = "fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1"
$asset = "..\app\src\main\assets\models\$model"
if (Test-Path $asset) { Copy-Item $asset $model -Force }
if (-not (Test-Path $model)) {
    Invoke-WebRequest "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task" -OutFile $model
}
if ((Get-FileHash $model -Algorithm SHA256).Hash.ToLower() -ne $sha) { throw "hand_landmarker.task checksum mismatch" }

# Embed the version into the app and the exe's file properties.
$appPy = Join-Path $PSScriptRoot "imaa\app.py"
$src = [IO.File]::ReadAllText($appPy) -replace 'APP_VERSION = "[^"]*"', "APP_VERSION = `"$Version`""
[IO.File]::WriteAllText($appPy, $src, (New-Object Text.UTF8Encoding($false)))
$v = ($Version -split '[.-]')[0..2] + @(0)
$vt = "$($v[0]), $($v[1]), $($v[2]), 0"
@"
VSVersionInfo(
  ffi=FixedFileInfo(filevers=($vt), prodvers=($vt)),
  kids=[
    StringFileInfo([StringTable('040904B0', [
      StringStruct('ProductName', 'Imaa'),
      StringStruct('FileDescription', 'Imaa - hand gesture control'),
      StringStruct('FileVersion', '$Version'),
      StringStruct('ProductVersion', '$Version'),
      StringStruct('OriginalFilename', 'Imaa.exe')])]),
    VarFileInfo([VarStruct('Translation', [1033, 1200])])
  ]
)
"@ | Set-Content version_info.txt -Encoding utf8

& $py -m PyInstaller imaa.spec --noconfirm --clean --distpath dist --workpath build
if ($LASTEXITCODE -ne 0) { throw "PyInstaller failed" }

# Smoke-test the packaged exe: model loads and one detection runs.
$report = Join-Path $env:TEMP "imaa-selftest.txt"
Remove-Item $report -ErrorAction SilentlyContinue
$p = Start-Process -FilePath "dist\Imaa.exe" -ArgumentList "--selftest", "`"$report`"" -Wait -PassThru
$result = if (Test-Path $report) { (Get-Content $report -Raw).Trim() } else { "no report" }
if ($p.ExitCode -ne 0 -or $result -ne "OK") { throw "Self-test failed: $result" }
Write-Host "Self-test: $result"
Get-Item dist\Imaa.exe | Select-Object Name, @{n="MB";e={[math]::Round($_.Length/1MB,1)}}
} finally {
    Pop-Location
}
