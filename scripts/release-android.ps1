[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version,
    [Parameter(Mandatory)]
    [ValidateNotNullOrEmpty()]
    [string]$Notes,
    [string]$SdkRoot = $env:ANDROID_HOME,
    [switch]$PrepareOnly
)

$ErrorActionPreference = 'Stop'
$repo = 'kloudja/o-meu-mes'
$tag = "android-v$Version"
$root = Split-Path $PSScriptRoot -Parent
$expectedCertificate = '36d789a4960225714fd93aa5ae625281932998b3a3cf5c7e864ed142f3be7763'

function Invoke-Checked {
    param([string]$Command, [Parameter(ValueFromRemainingArguments)] [string[]]$Arguments)
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Command failed with exit code $LASTEXITCODE." }
}

Push-Location $root
$previousJava = $env:JAVA_HOME
try {
    if (-not $SdkRoot) { $SdkRoot = Join-Path $root 'private/tools/android-sdk' }
    if (-not $env:JAVA_HOME) {
        $env:JAVA_HOME = (Get-Item 'private/tools/jdk-*' -ErrorAction SilentlyContinue |
            Sort-Object Name | Select-Object -Last 1).FullName
    }
    $gh = (Get-Command gh -ErrorAction SilentlyContinue).Source
    if (-not $gh) { $gh = Join-Path $env:ProgramFiles 'GitHub CLI/gh.exe' }
    $signer = Join-Path $SdkRoot 'build-tools/35.0.0/apksigner.bat'
    $aapt = Join-Path $SdkRoot 'build-tools/35.0.0/aapt.exe'
    $keystore = Join-Path $env:USERPROFILE '.android/debug.keystore'
    foreach ($path in @($gh, $signer, $aapt, $keystore)) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Required release tool or key is missing: $path" }
    }
    if ((Invoke-Checked git branch --show-current) -ne 'android') { throw 'Check out the android branch first.' }
    if ((Invoke-Checked git remote get-url origin) -ne "https://github.com/$repo.git") { throw 'Unexpected origin.' }
    if (Invoke-Checked git status --porcelain) { throw 'Commit Android changes before releasing.' }
    $tagRef = "refs/tags/$tag"
    $tagCommit = & git rev-parse --verify --quiet "$tagRef^{commit}"
    $hasTag = $LASTEXITCODE -eq 0
    if ($hasTag) {
        Invoke-Checked git merge-base --is-ancestor $tagCommit HEAD
        $commit = $tagCommit
    } else {
        $commit = Invoke-Checked git rev-parse HEAD
    }
    $gradle = (Invoke-Checked git show "${commit}:app/build.gradle.kts") -join "`n"
    if ($gradle -notmatch 'versionName\s*=\s*"([\d.]+)"' -or $Matches[1] -ne $Version) {
        throw "The release tag must match versionName in app/build.gradle.kts."
    }
    if ($gradle -notmatch 'versionCode\s*=\s*(\d+)' -or [int]$Matches[1] -lt 16) {
        throw 'The public APK needs a versionCode newer than the private bridge.'
    }
    $versionCode = [int]$Matches[1]
    $out = Join-Path $root "build/releases/$tag-$([Guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $releases = Invoke-Checked $gh release list --repo $repo --limit 100 --exclude-drafts --exclude-pre-releases --json tagName |
        ConvertFrom-Json
    $previous = $releases | Where-Object tagName -Match '^android-v\d+\.\d+\.\d+$' | Select-Object -First 1
    if ($previous) {
        $previousVersion = $previous.tagName.Substring('android-v'.Length)
        if ([version]$Version -le [version]$previousVersion) { throw 'An equal or newer Android release is already published.' }
        $previousName = "EntreTurnos-$previousVersion.apk"
        Invoke-Checked $gh release download $previous.tagName --repo $repo --pattern $previousName --dir $out
        $previousPackage = Invoke-Checked $aapt dump badging (Join-Path $out $previousName) | Select-Object -First 1
        if ($previousPackage -notmatch "versionCode='(\d+)'" -or $versionCode -le [int]$Matches[1]) {
            throw 'Increase versionCode to make this APK an Android update.'
        }
    }
    if (-not $hasTag) { Invoke-Checked git tag $tag $commit }
    Invoke-Checked git push --atomic origin refs/heads/android $tagRef

    $deadline = (Get-Date).AddMinutes(3)
    do {
        $runs = Invoke-Checked $gh run list --repo $repo --branch $tag --commit $commit --event push --json 'databaseId,workflowName' |
            ConvertFrom-Json
        $run = $runs | Where-Object workflowName -eq 'Android' | Select-Object -First 1
        if ($run) { break }
        Start-Sleep -Seconds 5
    } while ((Get-Date) -lt $deadline)
    if (-not $run) { throw "GitHub Actions did not report an Android run for $tag." }
    Invoke-Checked $gh run watch $run.databaseId --repo $repo --exit-status --interval 10

    Invoke-Checked $gh run download $run.databaseId --repo $repo --name entreturnos-unsigned --dir $out
    $unsigned = Join-Path $out 'app-release-unsigned.apk'
    $apk = Join-Path $out "EntreTurnos-$Version.apk"
    $keyOptions = @('--ks', $keystore, '--ks-key-alias', 'androiddebugkey')
    # These are Android's standard debug keystore passwords.
    $passwordOptions = @('--ks-pass', 'pass:android', '--key-pass', 'pass:android')
    Invoke-Checked $signer sign @keyOptions @passwordOptions --out $apk $unsigned
    $certificates = @(Invoke-Checked $signer verify --print-certs $apk |
        Select-String '^Signer #\d+ certificate SHA-256 digest: (\w+)$')
    if ($certificates.Count -ne 1 -or $certificates[0].Matches[0].Groups[1].Value -ne $expectedCertificate) {
        throw 'The APK signer does not match the existing EntreTurnos installation.'
    }
    Invoke-Checked python -B scripts/check-release-apk.py $apk
    if (Test-Path -LiteralPath 'scripts/audit-android-privacy.py') {
        Invoke-Checked python -B scripts/audit-android-privacy.py $apk
    }
    Write-Host "Signed APK: $apk"
    if (-not $PrepareOnly) {
        Invoke-Checked $gh release create $tag $apk --repo $repo --verify-tag --latest --title "EntreTurnos $Version" --notes $Notes
    }
} finally {
    $env:JAVA_HOME = $previousJava
    Pop-Location
}
