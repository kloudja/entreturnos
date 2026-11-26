$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$event = [Console]::In.ReadToEnd() | ConvertFrom-Json
if ($event.hook_event_name -ne 'Stop' -or -not $event.cwd) { return }
$workspace = Split-Path $root -Parent
$cwd = [IO.Path]::GetFullPath($event.cwd).TrimEnd('\', '/')
if ($cwd -ne $workspace -and $cwd -ne $root -and
    -not $cwd.StartsWith("$root\", [StringComparison]::OrdinalIgnoreCase)) { return }

Push-Location $root
try {
    $env:GIT_TERMINAL_PROMPT = '0'
    if ((git branch --show-current) -ne 'android') { return }
    $commit = git rev-parse HEAD
    if ($LASTEXITCODE -ne 0) { throw 'Could not read the Android commit.' }
    $upstream = git rev-parse refs/remotes/origin/android
    if ($LASTEXITCODE -ne 0) { throw 'Could not read origin/android.' }
    if ($commit -eq $upstream) { return }
    $trailers = git log -1 '--format=%(trailers:key=Android-Release,valueonly)' $commit
    if ($LASTEXITCODE -ne 0) { throw 'Could not read the delivery commit.' }
    if ($trailers -cne 'ready') { return }

    & "$PSScriptRoot\release-android.ps1" -PushOnly -ExpectedCommit $commit | Out-Null
    @{ systemMessage = "Push Android concluido ($($commit.Substring(0, 7))). Publicacao em segundo plano." } |
        ConvertTo-Json -Compress
} catch {
    $message = "Push Android por concluir. $($_.Exception.Message)"
    if ($event.stop_hook_active) {
        @{ systemMessage = $message } | ConvertTo-Json -Compress
    } else {
        @{ decision = 'block'; reason = $message } | ConvertTo-Json -Compress
    }
} finally {
    Pop-Location
}
