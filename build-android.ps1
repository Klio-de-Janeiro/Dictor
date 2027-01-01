$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

if (!$env:ANDROID_HOME) {
    $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
}

& (Join-Path $PSScriptRoot 'build-tinyasr-android.ps1')

Push-Location -LiteralPath android
try {
    .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
    if ($LASTEXITCODE) { throw 'Could not build or validate the Android APK' }
} finally {
    Pop-Location
}

New-Item -ItemType Directory -Path release -Force | Out-Null
Copy-Item -LiteralPath android/app/build/outputs/apk/debug/app-debug.apk -Destination release/Dictor-Android.apk -Force
