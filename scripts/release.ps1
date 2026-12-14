<#
.SYNOPSIS
    Squashes the current 'dev' branch into a single root commit on 'main' using the
    version number from app/build.gradle.kts, keeping the full history on 'dev'.

.DESCRIPTION
    - 'dev' always retains the complete commit history.
    - 'main' is always replaced with a single orphan commit containing the exact tree
      of 'dev' and the version number from app/build.gradle.kts (e.g. "v1.44.0").
    - Optionally bumps versionName and versionCode in app/build.gradle.kts on 'dev'
      before squashing (-Version or -Bump).
    - Pushes 'dev' and force-pushes 'main' to the remote unless -NoPush is specified.

.EXAMPLE
    .\scripts\release.ps1
    Squashes 'dev' onto 'main' with commit message "v<versionName>" and pushes both.

.EXAMPLE
    .\scripts\release.ps1 -Bump patch -Message "Improve night animal visibility"
    Bumps patch version + versionCode on 'dev', squashes onto 'main' as "vX.Y.Z: ...", and pushes.

.EXAMPLE
    .\scripts\release.ps1 -DryRun
    Shows what the script would do without modifying files, branches, or remotes.
#>
[CmdletBinding()]
param(
    [string]$Version,
    [ValidateSet('patch', 'minor', 'major')]
    [string]$Bump,
    [string]$Message,
    [string]$Remote = 'origin',
    [switch]$NoPush,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Invoke-Git {
    param([Parameter(Mandatory)][string[]]$Args)
    $output = & git @Args 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "git $($Args -join ' ') failed:`n$output"
    }
    return ($output | Out-String).Trim()
}

if ($Version -and $Bump) {
    throw 'Specify either -Version or -Bump, not both.'
}

# Verify we are on dev and have no uncommitted changes to tracked files
$currentBranch = Invoke-Git @('rev-parse', '--abbrev-ref', 'HEAD')
if ($currentBranch -ne 'dev') {
    throw "Expected to be on branch 'dev', but currently on '$currentBranch'. Switch to 'dev' first."
}

$dirty = Invoke-Git @('status', '--porcelain', '--untracked-files=no')
if ($dirty) {
    throw "Working tree has uncommitted changes to tracked files. Commit or stash them before releasing:`n$dirty"
}

$gradlePath = Join-Path $root 'app\build.gradle.kts'
if (-not (Test-Path $gradlePath)) {
    throw "Could not find $gradlePath"
}

$gradleContent = Get-Content -Path $gradlePath -Raw
$versionNameMatch = [regex]::Match($gradleContent, 'versionName\s*=\s*"([^"]+)"')
$versionCodeMatch = [regex]::Match($gradleContent, 'versionCode\s*=\s*(\d+)')
if (-not $versionNameMatch.Success -or -not $versionCodeMatch.Success) {
    throw "Could not parse versionName or versionCode from $gradlePath"
}

$currentVersion = $versionNameMatch.Groups[1].Value
$currentCode = [int]$versionCodeMatch.Groups[1].Value
$targetVersion = $currentVersion
$targetCode = $currentCode

if ($Bump) {
    if ($currentVersion -notmatch '^\d+\.\d+\.\d+$') {
        throw "Cannot auto-bump non-semver versionName '$currentVersion'. Use -Version instead."
    }
    $parts = $currentVersion.Split('.')
    $maj = [int]$parts[0]; $min = [int]$parts[1]; $pat = [int]$parts[2]
    switch ($Bump) {
        'major' { $maj++; $min = 0; $pat = 0 }
        'minor' { $min++; $pat = 0 }
        'patch' { $pat++ }
    }
    $targetVersion = "$maj.$min.$pat"
    $targetCode = $currentCode + 1
} elseif ($Version) {
    $targetVersion = $Version.TrimStart('v')
    if ($targetVersion -ne $currentVersion) {
        $targetCode = $currentCode + 1
    }
}

$commitMessage = if ($Message) { "v${targetVersion}: $Message" } else { "v${targetVersion}" }

Write-Host "==> Release plan:" -ForegroundColor Cyan
Write-Host "    Source branch : dev (full history preserved)"
Write-Host "    Target branch : main (single squashed root commit)"
Write-Host "    Version       : $currentVersion (code $currentCode) -> $targetVersion (code $targetCode)"
Write-Host "    Main commit   : $commitMessage"
Write-Host "    Push remote   : $(if ($NoPush) { 'disabled (-NoPush)' } else { $Remote })"

if ($DryRun) {
    Write-Host '==> Dry run complete. No changes were made.' -ForegroundColor Yellow
    exit 0
}

# Bump version on dev if requested
if ($targetVersion -ne $currentVersion -or $targetCode -ne $currentCode) {
    Write-Host "==> Bumping version in app/build.gradle.kts to $targetVersion (versionCode $targetCode)..." -ForegroundColor Cyan
    $updated = [regex]::Replace($gradleContent, 'versionCode\s*=\s*\d+', "versionCode = $targetCode", 1)
    $updated = [regex]::Replace($updated, 'versionName\s*=\s*"[^"]+"', "versionName = `"$targetVersion`"", 1)
    Set-Content -Path $gradlePath -Value $updated -NoNewline -Encoding UTF8

    Invoke-Git @('add', 'app/build.gradle.kts') | Out-Null
    Invoke-Git @('commit', '-m', "Bump to v$targetVersion") | Out-Null
}

# Create a single parentless commit on 'main' from the exact tree of 'dev'
Write-Host "==> Creating single squashed commit on 'main'..." -ForegroundColor Cyan
$tree = Invoke-Git @('rev-parse', 'dev^{tree}')
$newMainCommit = Invoke-Git @('commit-tree', $tree, '-m', $commitMessage)
Invoke-Git @('branch', '-f', 'main', $newMainCommit) | Out-Null

$mainCount = Invoke-Git @('rev-list', '--count', 'main')
Write-Host "    main -> $newMainCommit ($mainCount commit total)" -ForegroundColor Green

if (-not $NoPush) {
    Write-Host "==> Pushing 'dev' and force-pushing 'main' to '$Remote'..." -ForegroundColor Cyan
    Invoke-Git @('push', $Remote, 'dev') | Out-Null
    Invoke-Git @('push', '--force', $Remote, 'main') | Out-Null
    Write-Host "==> Release v$targetVersion pushed!" -ForegroundColor Green
} else {
    Write-Host "==> Done locally (-NoPush). Run 'git push $Remote dev' and 'git push --force $Remote main' when ready." -ForegroundColor Yellow
}
