param([string[]]$Abi)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$revision = 'c2e03f26442ab2e4b9e14c3919a85eede2f86d84'
$root = Join-Path $PSScriptRoot 'build/android-tinyasr'
$source = Join-Path $root $revision
New-Item -ItemType Directory -Force $source | Out-Null
if (!(Test-Path -LiteralPath (Join-Path $source '.ready'))) {
    $headers = @{ 'User-Agent' = 'Dictor-build' }
    $tree = Invoke-RestMethod -Headers $headers -Uri "https://api.github.com/repos/dkaraush/tinyasr/git/trees/$($revision)?recursive=1"
    if ($tree.truncated) { throw 'Incomplete upstream TinyASR source listing' }
    $files = $tree.tree | Where-Object {
        $_.type -eq 'blob' -and $_.path -match '^(src/|include/|Cargo\.toml$|Cargo\.lock$|README\.md$|LICENSE$)'
    }
    foreach ($file in $files) {
        $path = Join-Path $source $file.path
        if ((Test-Path -LiteralPath $path) -and (& git hash-object -- $path) -eq $file.sha) { continue }
        New-Item -ItemType Directory -Force (Split-Path -Parent $path) | Out-Null
        & curl.exe -fLsS --max-time 60 --retry 2 -o $path "https://raw.githubusercontent.com/dkaraush/tinyasr/$revision/$($file.path)"
        if ($LASTEXITCODE -or (& git hash-object -- $path) -ne $file.sha) {
            throw "Could not verify TinyASR source file $($file.path)"
        }
    }
    New-Item -ItemType File -Force (Join-Path $source '.ready') | Out-Null
}

$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$ndk = $env:ANDROID_NDK_HOME
if (!$ndk) { $ndk = Join-Path $sdk 'ndk/28.2.13676358' }
$llvm = Join-Path $ndk 'toolchains/llvm/prebuilt/windows-x86_64/bin'
$clang = Join-Path $llvm 'clang.exe'
if (!(Test-Path -LiteralPath $clang)) {
    throw 'Install Android NDK r28c with SDK Manager or set ANDROID_NDK_HOME to an installed NDK r28 or newer.'
}

$cargo = 'cargo'
$localCargo = Join-Path $PSScriptRoot 'build/cargo/bin/cargo.exe'
if (Test-Path -LiteralPath $localCargo) {
    $env:CARGO_HOME = Join-Path $PSScriptRoot 'build/cargo'
    $env:RUSTUP_HOME = Join-Path $PSScriptRoot 'build/rustup'
    $cargo = $localCargo
}
$bridge = Join-Path $PSScriptRoot 'android/app/src/main/cpp/tinyasr_bridge.c'
$output = Join-Path $root 'jniLibs'

$targets = @(
    @{ Abi = 'arm64-v8a'; Rust = 'aarch64-linux-android'; Clang = 'aarch64-linux-android29' }
    @{ Abi = 'armeabi-v7a'; Rust = 'armv7-linux-androideabi'; Clang = 'armv7a-linux-androideabi29' }
    @{ Abi = 'x86_64'; Rust = 'x86_64-linux-android'; Clang = 'x86_64-linux-android29' }
    @{ Abi = 'x86'; Rust = 'i686-linux-android'; Clang = 'i686-linux-android29' }
)
foreach ($target in $targets) {
    if ($Abi -and $Abi -notcontains $target.Abi) { continue }
    $targetDir = Join-Path (Join-Path $root 'target') $target.Abi
    $rustFlags = @()
    if ($target.Abi -eq 'armeabi-v7a') { $rustFlags = @('--', '-C', 'target-feature=+neon') }
    & $cargo rustc --manifest-path (Join-Path $source 'Cargo.toml') --release --features c-api --target $target.Rust --target-dir $targetDir @rustFlags
    if ($LASTEXITCODE) { throw "TinyASR Rust build failed for $($target.Abi)" }
    $directory = Join-Path $output $target.Abi
    New-Item -ItemType Directory -Force $directory | Out-Null
    $binary = Join-Path $directory 'libdictor_tinyasr.so'
    $static = Join-Path $targetDir "$($target.Rust)/release/libtinyasr.a"
    & $clang "--target=$($target.Clang)" -O2 -fPIC -shared '-Wl,--exclude-libs,ALL' '-Wl,-z,max-page-size=16384' '-Wl,--no-undefined' '-Wl,-soname,libdictor_tinyasr.so' -I (Join-Path $source 'include') $bridge $static -ldl -lm -llog -o $binary
    if ($LASTEXITCODE) { throw "TinyASR JNI link failed for $($target.Abi)" }
    & (Join-Path $llvm 'llvm-strip.exe') --strip-unneeded $binary
    if ($LASTEXITCODE) { throw "TinyASR strip failed for $($target.Abi)" }
}
