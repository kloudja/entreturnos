[CmdletBinding(DefaultParameterSetName = 'Manual')]
param(
    [Parameter(Mandatory, ParameterSetName = 'Manual')]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version,
    [Parameter(Mandatory, ParameterSetName = 'Manual')]
    [ValidateNotNullOrEmpty()]
    [string]$Notes,
    [string]$SdkRoot = $env:ANDROID_HOME,
    [Parameter(ParameterSetName = 'Manual')]
    [switch]$PrepareOnly,
    [Parameter(Mandatory, ParameterSetName = 'Push')]
    [switch]$PushOnly,
    [Parameter(ParameterSetName = 'Push')]
    [ValidatePattern('^[0-9a-f]{40}$')]
    [string]$ExpectedCommit,
    [Parameter(Mandatory, ParameterSetName = 'Publish')]
    [switch]$PublishPending
)

$ErrorActionPreference = 'Stop'
$repo = 'kloudja/o-meu-mes'
$root = Split-Path $PSScriptRoot -Parent
$expectedCertificate = '36d789a4960225714fd93aa5ae625281932998b3a3cf5c7e864ed142f3be7763'

function Invoke-Checked {
    param([string]$Command, [Parameter(ValueFromRemainingArguments)] [string[]]$Arguments)
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Command failed with exit code $LASTEXITCODE." }
}

function Get-AndroidVersion([string]$Commit) {
    $gradle = (Invoke-Checked git show "${Commit}:app/build.gradle.kts") -join "`n"
    if ($gradle -notmatch 'versionName\s*=\s*"(\d+\.\d+\.\d+)"') {
        throw "Invalid versionName in $Commit."
    }
    $name = $Matches[1]
    if ($gradle -notmatch 'versionCode\s*=\s*(\d+)') { throw "Invalid versionCode in $Commit." }
    return @{ Name = [version]$name; Code = [int]$Matches[1] }
}

function Push-AndroidRelease([string]$Commit, [string]$Tag, [string]$TagCommit = $Commit) {
    $tagRef = "refs/tags/$Tag"
    $existingTagCommit = & git rev-parse --verify --quiet "$tagRef^{commit}"
    if ($LASTEXITCODE -ne 0) {
        Invoke-Checked git tag $Tag $TagCommit
    } elseif ($existingTagCommit -ne $TagCommit) {
        throw "$Tag already points to another commit."
    }
    Invoke-Checked git push --atomic origin "${Commit}:refs/heads/android" "${tagRef}:$tagRef"
}

function Get-PublishedAndroidTag {
    $releases = Invoke-Checked $gh release list --repo $repo --limit 100 --exclude-drafts --exclude-pre-releases --json tagName |
        ConvertFrom-Json
    $releases | Where-Object tagName -Match '^android-v\d+\.\d+\.\d+$' |
        Sort-Object { [version]$_.tagName.Substring('android-v'.Length) } -Descending |
        Select-Object -First 1 -ExpandProperty tagName
}

function Get-AndroidRun([string]$Tag, [string]$Commit) {
    Invoke-Checked $gh run list --repo $repo --workflow android.yml --branch $Tag --commit $Commit --event push --limit 1 --json 'databaseId,status,conclusion' |
        ConvertFrom-Json
}

function Publish-AndroidApk([string]$Tag, [string]$Commit, [long]$RunId, [string]$ReleaseNotes, [string]$PreviousTag) {
    $releaseVersion = $Tag.Substring('android-v'.Length)
    $android = Get-AndroidVersion $Commit
    if ($android.Name -ne [version]$releaseVersion -or $android.Code -lt 16) {
        throw "The tag must match the Android release version in $Commit."
    }
    if (-not $SdkRoot) { $SdkRoot = Join-Path $root 'private/tools/android-sdk' }
    if (-not $env:JAVA_HOME) {
        $env:JAVA_HOME = (Get-Item 'private/tools/jdk-*' -ErrorAction SilentlyContinue |
            Sort-Object Name | Select-Object -Last 1).FullName
    }
    $signer = Join-Path $SdkRoot 'build-tools/35.0.0/apksigner.bat'
    $aapt = Join-Path $SdkRoot 'build-tools/35.0.0/aapt.exe'
    $keystore = Join-Path $env:USERPROFILE '.android/debug.keystore'
    foreach ($path in @($gh, $signer, $aapt, $keystore)) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Required release tool or key is missing: $path" }
    }
    $out = Join-Path $root "build/releases/$Tag-$([Guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    if ($PreviousTag) {
        $previousVersion = $PreviousTag.Substring('android-v'.Length)
        if ($android.Name -le [version]$previousVersion) { throw 'An equal or newer Android release is already published.' }
        $previousName = "EntreTurnos-$previousVersion.apk"
        Invoke-Checked $gh release download $PreviousTag --repo $repo --pattern $previousName --dir $out
        $previousPackage = Invoke-Checked $aapt dump badging (Join-Path $out $previousName) | Select-Object -First 1
        if ($previousPackage -notmatch "versionCode='(\d+)'" -or $android.Code -le [int]$Matches[1]) {
            throw 'Increase versionCode to make this APK an Android update.'
        }
    }

    Invoke-Checked $gh run download $RunId --repo $repo --name entreturnos-unsigned --dir $out
    $unsigned = Join-Path $out 'app-release-unsigned.apk'
    $apk = Join-Path $out "EntreTurnos-$releaseVersion.apk"
    $keyOptions = @('--ks', $keystore, '--ks-key-alias', 'androiddebugkey')
    # These are Android's standard debug keystore passwords.
    $passwordOptions = @('--ks-pass', 'pass:android', '--key-pass', 'pass:android')
    Invoke-Checked $signer sign @keyOptions @passwordOptions --out $apk $unsigned
    $certificates = @(Invoke-Checked $signer verify --print-certs $apk |
        Select-String '^Signer #\d+ certificate SHA-256 digest: (\w+)$')
    if ($certificates.Count -ne 1 -or $certificates[0].Matches[0].Groups[1].Value -ne $expectedCertificate) {
        throw 'The APK signer does not match the existing EntreTurnos installation.'
    }
    $package = Invoke-Checked $aapt dump badging $apk | Select-Object -First 1
    $expectedPackage = "package: name='pt.escala.offline' versionCode='$($android.Code)' versionName='$releaseVersion'"
    if (-not $package.StartsWith($expectedPackage)) { throw 'The APK package or version does not match the release.' }
    Invoke-Checked python -B scripts/check-release-apk.py $apk
    if (Test-Path -LiteralPath 'scripts/audit-android-privacy.py') {
        Invoke-Checked python -B scripts/audit-android-privacy.py $apk
    }
    Write-Host "Signed APK: $apk"
    if (-not $PrepareOnly) {
        Invoke-Checked $gh release create $Tag $apk --repo $repo --verify-tag --latest --title "EntreTurnos $releaseVersion" --notes $ReleaseNotes
    }
}

Push-Location $root
$previousJava = $env:JAVA_HOME
try {
    if ((Invoke-Checked git remote get-url origin) -ne "https://github.com/$repo.git" -or
        (Invoke-Checked git remote get-url --push origin) -ne "https://github.com/$repo.git") {
        throw 'Unexpected origin.'
    }
    if (-not $PublishPending) {
        if ((Invoke-Checked git branch --show-current) -ne 'android') { throw 'Check out the android branch first.' }
        if (Invoke-Checked git status --porcelain) { throw 'Commit Android changes before releasing.' }
    }

    if ($PushOnly) {
        $commit = Invoke-Checked git rev-parse HEAD
        if ($ExpectedCommit -and $commit -ne $ExpectedCommit) { throw 'HEAD changed before the push.' }
        $upstream = Invoke-Checked git rev-parse refs/remotes/origin/android
        if ($commit -eq $upstream) { return }
        Invoke-Checked git merge-base --is-ancestor $upstream $commit
        $trailers = Invoke-Checked git log -1 '--format=%(trailers:key=Android-Release,valueonly)' $commit
        if ($trailers -cne 'ready') { throw 'Mark the completed delivery commit with Android-Release: ready.' }
        $android = Get-AndroidVersion $commit
        $previous = Get-AndroidVersion $upstream
        if ($android.Name -le $previous.Name -or $android.Code -le $previous.Code) {
            throw 'Increase both versionName and versionCode before pushing the release.'
        }
        Push-AndroidRelease $commit "android-v$($android.Name)"
        return
    }

    $gh = (Get-Command gh -ErrorAction SilentlyContinue).Source
    if (-not $gh) { $gh = Join-Path $env:ProgramFiles 'GitHub CLI/gh.exe' }
    $previousTag = Get-PublishedAndroidTag

    if ($PublishPending) {
        $tags = Invoke-Checked git tag --list 'android-v*' --sort=version:refname
        foreach ($tag in $tags) {
            if ($tag -notmatch '^android-v(\d+\.\d+\.\d+)$') { continue }
            if ($previousTag -and [version]$Matches[1] -le [version]$previousTag.Substring('android-v'.Length)) { continue }
            $commit = Invoke-Checked git rev-parse "refs/tags/$tag^{commit}"
            $trailers = Invoke-Checked git log -1 '--format=%(trailers:key=Android-Release,valueonly)' $commit
            if ($trailers -cne 'ready') { continue }
            $remoteTag = Invoke-Checked git ls-remote origin "refs/tags/$tag" "refs/tags/$tag^{}"
            if (-not ($remoteTag -match "^$commit\s")) { continue }
            $run = Get-AndroidRun $tag $commit
            if (-not $run -or $run.status -ne 'completed') { break }
            if ($run.conclusion -ne 'success') { continue }
            $notes = Invoke-Checked git log -1 --format=%s $commit
            Publish-AndroidApk $tag $commit $run.databaseId $notes $previousTag
            $previousTag = $tag
        }
        return
    }

    $tag = "android-v$Version"
    if ($previousTag -and [version]$Version -le [version]$previousTag.Substring('android-v'.Length)) {
        throw 'An equal or newer Android release is already published.'
    }
    $head = Invoke-Checked git rev-parse HEAD
    $commit = & git rev-parse --verify --quiet "refs/tags/$tag^{commit}"
    if ($LASTEXITCODE -ne 0) { $commit = $head }
    Invoke-Checked git merge-base --is-ancestor $commit $head
    $android = Get-AndroidVersion $commit
    if ($android.Name -ne [version]$Version -or $android.Code -lt 16) {
        throw 'The tag must match a public Android release version.'
    }
    if ($previousTag) {
        $previous = Get-AndroidVersion "refs/tags/$previousTag"
        if ($android.Code -le $previous.Code) { throw 'Increase versionCode before pushing the release.' }
    }
    Push-AndroidRelease $head $tag -TagCommit $commit

    $deadline = (Get-Date).AddMinutes(3)
    do {
        $run = Get-AndroidRun $tag $commit
        if ($run) { break }
        Start-Sleep -Seconds 5
    } while ((Get-Date) -lt $deadline)
    if (-not $run) { throw "GitHub Actions did not report an Android run for $tag." }
    Invoke-Checked $gh run watch $run.databaseId --repo $repo --exit-status --interval 10
    Publish-AndroidApk $tag $commit $run.databaseId $Notes $previousTag
} finally {
    $env:JAVA_HOME = $previousJava
    Pop-Location
}
