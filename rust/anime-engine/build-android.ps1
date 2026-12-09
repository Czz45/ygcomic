[CmdletBinding()]
param(
    [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [switch]$Online
)

$ErrorActionPreference = 'Stop'
$crate = $PSScriptRoot
$project = (Resolve-Path -LiteralPath (Join-Path $crate '..\..')).Path
$ndk = (Resolve-Path -LiteralPath (Join-Path $Sdk 'ndk\27.0.12077973')).Path
$env:ANDROID_NDK_HOME = $ndk
$env:Path = (Join-Path $env:USERPROFILE '.cargo\bin') + ';' + $env:Path
$env:RUSTFLAGS = '-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384'
$output = Join-Path $crate 'target\jniLibs'
$manifest = Join-Path $crate 'Cargo.toml'
$flags = @('ndk', '--platform', '26', '-t', 'arm64-v8a', '-t', 'x86_64', '-o', $output,
    'build', '--lib', '--release', '--locked', '--manifest-path', $manifest)
if (!$Online) { $flags += '--offline' }
Push-Location -LiteralPath $crate
try {
    & cargo @flags
    if ($LASTEXITCODE -ne 0) { throw "cargo ndk failed with exit $LASTEXITCODE" }
} finally {
    Pop-Location
}

$readelf = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe'
foreach ($abi in @('arm64-v8a', 'x86_64')) {
    $so = Join-Path $output "$abi\libyg_anime_engine.so"
    $elf = & $readelf -h -W -l --dyn-syms $so
    if ($LASTEXITCODE -ne 0) { throw "Cannot inspect $abi library" }
    $loads = @($elf | Where-Object { $_ -match '^\s*LOAD\s' })
    if ($loads.Count -eq 0 -or @($loads | Where-Object { $_ -notmatch '\s0x[4-9a-fA-F][0-9a-fA-F]{3}\s*$' }).Count -gt 0) {
        throw "Unexpected LOAD alignment in $abi"
    }
    if (!($elf -match 'Java_com_yg_comic_anime_AnimeNative_nativeCall')) { throw "JNI symbol missing in $abi" }
    $abiDir = Join-Path $project "app\src\main\jniLibs\$abi"
    if (!(Test-Path -LiteralPath $abiDir -PathType Container)) { New-Item -ItemType Directory -Path $abiDir | Out-Null }
    Copy-Item -LiteralPath $so -Destination (Join-Path $abiDir 'libyg_anime_engine.so') -Force
    "${abi}: JNI export and 16 KiB LOAD alignment verified"
}
