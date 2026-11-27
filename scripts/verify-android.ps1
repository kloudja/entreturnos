<#
.SYNOPSIS
Deterministic Windows diagnostics and CI-parity validation helper for EntreTurnos.

.DESCRIPTION
Works in any fresh clone or Git worktree without private workstation files.
Supports environment diagnostics (-Doctor), foundation/discovery checks
(-FoundationOnly), parser suite (-ParserOnly), targeted Android unit tests
(-TestFilter), or the full CI-equivalent Android build and APK verification.
#>
[CmdletBinding(DefaultParameterSetName = 'Full')]
param(
    [Parameter(ParameterSetName = 'Doctor')]
    [switch]$Doctor,
    [Parameter(ParameterSetName = 'Foundation')]
    [switch]$FoundationOnly,
    [Parameter(ParameterSetName = 'Parser')]
    [switch]$ParserOnly,
    [Parameter(ParameterSetName = 'Filter')]
    [string]$TestFilter
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent

function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/java.exe') -PathType Leaf)) {
        return $env:JAVA_HOME
    }
    $localJdk = Get-Item (Join-Path $root 'private/tools/jdk-*') -ErrorAction SilentlyContinue |
        Sort-Object Name | Select-Object -Last 1
    if ($localJdk -and (Test-Path -LiteralPath (Join-Path $localJdk.FullName 'bin/java.exe') -PathType Leaf)) {
        return $localJdk.FullName
    }
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if ($javaCmd) {
        return Split-Path (Split-Path $javaCmd.Source -Parent) -Parent
    }
    return $null
}

function Resolve-AndroidSdk {
    if ($env:ANDROID_HOME -and (Test-Path -LiteralPath $env:ANDROID_HOME -PathType Container)) {
        return $env:ANDROID_HOME
    }
    $localProps = Join-Path $root 'local.properties'
    if (Test-Path -LiteralPath $localProps -PathType Leaf) {
        $line = Get-Content -LiteralPath $localProps | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($line) {
            $raw = ($line -split '=', 2)[1].Trim()
            $unescaped = $raw -replace '\\\\', '\' -replace '\\:', ':'
            if (Test-Path -LiteralPath $unescaped -PathType Container) {
                return $unescaped
            }
        }
    }
    $localSdk = Join-Path $root 'private/tools/android-sdk'
    if (Test-Path -LiteralPath $localSdk -PathType Container) {
        return $localSdk
    }
    return $null
}

function Get-NativeFirstLine {
    param([string]$Executable, [string[]]$Arguments)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $lines = & $Executable @Arguments 2>&1
        return (($lines | Select-Object -First 1) -as [string]).Trim()
    } finally {
        $ErrorActionPreference = $prev
    }
}

function Invoke-Step {
    param(
        [string]$Name,
        [scriptblock]$Action
    )
    Write-Host "==> $Name" -ForegroundColor Cyan
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $global:LASTEXITCODE = 0
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $Action
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    $sw.Stop()
    if ($code -ne 0) {
        Write-Host "FAIL: $Name (exit $code, $([math]::Round($sw.Elapsed.TotalSeconds, 1))s)" -ForegroundColor Red
        exit $code
    }
    Write-Host "PASS: $Name ($([math]::Round($sw.Elapsed.TotalSeconds, 1))s)" -ForegroundColor Green
}

Push-Location $root
$previousJava = $env:JAVA_HOME
$previousSdk = $env:ANDROID_HOME
try {
    $javaHome = Resolve-JavaHome
    $sdkRoot = Resolve-AndroidSdk
    $pythonCmd = Get-Command python -ErrorAction SilentlyContinue

    if ($Doctor) {
        $ok = $true
        Write-Host "EntreTurnos environment doctor ($root)" -ForegroundColor Cyan

        $branch = (& git branch --show-current 2>$null)
        $head = (& git rev-parse --short HEAD 2>$null)
        Write-Host "  Git: branch='$branch' HEAD=$head"

        if ($pythonCmd) {
            $pyVer = Get-NativeFirstLine $pythonCmd.Source @('--version')
            Write-Host "  [OK] Python: $pyVer"
        } else {
            Write-Host "  [MISSING] Python 3 not found in PATH" -ForegroundColor Red
            $ok = $false
        }

        if ($javaHome) {
            $javaExe = Join-Path $javaHome 'bin/java.exe'
            $javaVer = Get-NativeFirstLine $javaExe @('-version')
            Write-Host "  [OK] JDK: $javaHome ($javaVer)"
        } else {
            Write-Host "  [MISSING] JDK 17 not found (set JAVA_HOME)" -ForegroundColor Red
            $ok = $false
        }

        if ($sdkRoot) {
            Write-Host "  [OK] Android SDK: $sdkRoot"
            $platform36 = Join-Path $sdkRoot 'platforms/android-36'
            $buildTools35 = Join-Path $sdkRoot 'build-tools/35.0.0'
            $adb = Join-Path $sdkRoot 'platform-tools/adb.exe'
            Write-Host ("  [{0}] Platform android-36" -f $(if (Test-Path -LiteralPath $platform36) { 'OK' } else { 'MISSING' }))
            Write-Host ("  [{0}] Build-Tools 35.0.0" -f $(if (Test-Path -LiteralPath $buildTools35) { 'OK' } else { 'MISSING' }))
            if (-not (Test-Path -LiteralPath $platform36) -or -not (Test-Path -LiteralPath $buildTools35)) {
                $ok = $false
            }
            if (Test-Path -LiteralPath $adb -PathType Leaf) {
                $prevErr = $ErrorActionPreference
                $ErrorActionPreference = 'Continue'
                try {
                    $adbOut = @(& $adb devices 2>&1)
                    if ($LASTEXITCODE -eq 0) {
                        $devices = @($adbOut | Select-Object -Skip 1 | Where-Object { ("$_").Trim() -ne '' })
                        Write-Host "  [OK] adb available (attached devices: $($devices.Count))"
                    } else {
                        Write-Host "  [OK] adb binary present (device daemon unavailable in this environment)"
                    }
                } finally {
                    $ErrorActionPreference = $prevErr
                }
            } else {
                Write-Host "  [WARN] platform-tools/adb.exe not found (needed for emulator tests)" -ForegroundColor Yellow
            }
        } else {
            Write-Host "  [MISSING] Android SDK not found (set ANDROID_HOME or local.properties sdk.dir)" -ForegroundColor Red
            $ok = $false
        }

        if ($ok) {
            Write-Host "Doctor result: READY" -ForegroundColor Green
            exit 0
        }
        Write-Host "Doctor result: MISSING REQUIRED TOOLCHAIN COMPONENTS" -ForegroundColor Red
        exit 1
    }

    if (-not $pythonCmd) {
        throw 'Python 3 is required in PATH.'
    }

    if ($FoundationOnly) {
        Invoke-Step 'Foundation links and skills check' { & $pythonCmd.Source -B scripts/check-foundation.py }
        Invoke-Step 'Python source discovery tests' { & $pythonCmd.Source -B -m unittest discover -s tests -v }
        exit 0
    }

    if (-not $javaHome) {
        throw 'JDK 17 not found. Set JAVA_HOME before running Gradle.'
    }
    $env:JAVA_HOME = $javaHome
    if ($sdkRoot -and -not $env:ANDROID_HOME) {
        $env:ANDROID_HOME = $sdkRoot
    }

    if ($ParserOnly) {
        Invoke-Step 'Standalone parser tests (:parser:check)' { & .\gradlew.bat --no-daemon :parser:check }
        exit 0
    }

    if ($TestFilter) {
        Invoke-Step "Targeted Android unit tests ($TestFilter)" {
            & .\gradlew.bat --no-daemon :app:testDebugUnitTest --tests $TestFilter
        }
        exit 0
    }

    Invoke-Step 'Foundation links and skills check' { & $pythonCmd.Source -B scripts/check-foundation.py }
    Invoke-Step 'Python source discovery tests' { & $pythonCmd.Source -B -m unittest discover -s tests -v }
    Invoke-Step 'Gradle CI suite (:parser:check :app:testDebugUnitTest :app:lintRelease :app:assembleRelease)' {
        & .\gradlew.bat --no-daemon :parser:check :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
    }
    Invoke-Step 'Release APK synthetic asset allowlist check' {
        & $pythonCmd.Source -B scripts/check-release-apk.py app/build/outputs/apk/release/app-release-unsigned.apk
    }
    Write-Host "All Android verification checks passed." -ForegroundColor Green
} finally {
    $env:JAVA_HOME = $previousJava
    $env:ANDROID_HOME = $previousSdk
    Pop-Location
}
