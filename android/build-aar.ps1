<#
.SYNOPSIS
    Builds the gomobile AAR (Go croc core) into android/app/libs/croc.aar.

.DESCRIPTION
    - Binds ./mobile with -tags croc_no_tailcat (relay-only: no Tailscale
      Tailcat/DERP data plane, no gvisor/magicsock in the APK).
    - Targets arm64-v8a (phones) and x86_64 (emulator) at Android API 26+.
    - Requires: Go (matching go.mod), JDK 21, Android SDK + an NDK.
      Run from anywhere; paths are auto-detected with overrides below.
#>
param(
    [string]$JavaHome,
    [string]$AndroidHome = "$env:LOCALAPPDATA\Android\Sdk",
    [string]$NdkHome
)

$ErrorActionPreference = "Stop"

if (-not $JavaHome) {
    $candidate = Get-ChildItem "C:\Program Files\Eclipse Adoptium\jdk-21*-hotspot" -Directory |
        Sort-Object Name -Descending | Select-Object -First 1
    if (-not $candidate) { throw "JDK 21 not found; pass -JavaHome" }
    $JavaHome = $candidate.FullName
}
if (-not $NdkHome) {
    $ndkCandidate = Get-ChildItem "$AndroidHome\ndk" -Directory |
        Sort-Object Name -Descending | Select-Object -First 1
    if (-not $ndkCandidate) { throw "No NDK under $AndroidHome\ndk; pass -NdkHome" }
    $NdkHome = $ndkCandidate.FullName
}

$env:JAVA_HOME = $JavaHome
$env:ANDROID_HOME = $AndroidHome
$env:ANDROID_NDK_HOME = $NdkHome
$env:Path = [System.Environment]::GetEnvironmentVariable('Path','Machine') + ';' +
            [System.Environment]::GetEnvironmentVariable('Path','User') + ';' +
            "$JavaHome\bin;$env:USERPROFILE\go\bin;$AndroidHome\platform-tools"

$repoRoot = Split-Path $PSScriptRoot -Parent
New-Item -ItemType Directory -Force -Path "$PSScriptRoot\app\libs" | Out-Null

Push-Location $repoRoot
try {
    Write-Host "JAVA_HOME=$JavaHome"
    Write-Host "ANDROID_NDK_HOME=$NdkHome"
    gomobile init
    gomobile bind -tags croc_no_tailcat -target android/arm64,android/amd64 -androidapi 26 `
        -o android/app/libs/croc.aar ./mobile
    Write-Host "Wrote android/app/libs/croc.aar"
} finally {
    Pop-Location
}
