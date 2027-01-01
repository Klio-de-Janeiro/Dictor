$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$python = Join-Path $PSScriptRoot '.venv-build\Scripts\python.exe'
if (!(Test-Path -LiteralPath $python)) {
    py -3.11 -m venv .venv-build
    if ($LASTEXITCODE) { throw 'Could not create the Python 3.11 build environment' }
}

& $python -m pip install -r windows/requirements.txt
if ($LASTEXITCODE) { throw 'Could not install Windows build dependencies' }

$iconFile = Join-Path $PSScriptRoot 'windows\assets\dictor.ico'
$bundle = Join-Path $PSScriptRoot 'build\windows\bundle'
& $python -m PyInstaller --noconfirm --windowed --onedir --name Dictor `
    --distpath $bundle --workpath build/windows --specpath build/windows `
    --collect-all sherpa_onnx --collect-binaries wasmtime --add-data "$(Join-Path $PSScriptRoot 'models'):models" `
    --add-data "$(Join-Path $PSScriptRoot 'windows/assets/tinyasr'):windows/assets/tinyasr" `
    --icon $iconFile --add-data "${iconFile}:windows/assets" `
    --add-data "$(Join-Path $PSScriptRoot 'windows/assets/dictor-mark.png'):windows/assets" windows/dictor.py
if ($LASTEXITCODE) { throw 'Could not build Dictor.exe' }

$app = Join-Path $bundle Dictor
Copy-Item -LiteralPath 'install-windows.ps1' -Destination $app
New-Item -ItemType Directory -Path release -Force | Out-Null
Compress-Archive -LiteralPath $app -DestinationPath release/Dictor-Windows-x64.zip -Force
