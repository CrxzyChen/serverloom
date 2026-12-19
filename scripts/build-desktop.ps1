#requires -Version 7.2
# Isolated local candidate. Publishing is never requested.
[CmdletBinding()]
param(
    [string]$WorkDir,
    [switch]$UseInstalledDependencies
)
$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'This build produces the Windows x64 installer and portable archive.' }
$repo = Split-Path -Parent $PSScriptRoot
$spaceArgs = @('plan','desktop')
if ($WorkDir) { $spaceArgs += [IO.Path]::GetFullPath($WorkDir) }
$stage = node "$PSScriptRoot/build-space.mjs" @spaceArgs
if ($LASTEXITCODE -or -not $stage) { throw 'Desktop build space check failed.' }
if ((Test-Path -LiteralPath $stage) -or $stage -match '[^\x00-\x7F]' -or
    $stage.StartsWith($repo + '\',[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Choose a new ASCII work directory outside this checkout.'
}
function Assert-DesktopStep([string]$Name) {
    if ($LASTEXITCODE -ne 0) { throw "Failed step $Name ($LASTEXITCODE)" }
}
$vars = @('TEMP','TMP','GOCACHE','npm_config_cache','GOTOOLCHAIN','GOSUMDB')
$original = @{}
foreach ($name in $vars) { $original[$name] = [Environment]::GetEnvironmentVariable($name) }
Push-Location -LiteralPath $repo
try {
    node scripts/privacy-check.mjs
    Assert-DesktopStep 'source privacy'
    $inputs = @(git -c core.quotePath=false ls-files --cached --others --exclude-standard)
    Assert-DesktopStep 'source manifest'
    if (-not ($inputs -contains 'package.json')) { throw 'Missing package manifest.' }
    $env:TEMP = Join-Path $stage 'temp'
    $env:TMP = $env:TEMP
    $env:GOTOOLCHAIN = 'go1.26.8'
    $env:GOSUMDB = 'sum.golang.org'
    if (-not $env:GOCACHE) { $env:GOCACHE = Join-Path $stage 'go-cache' }
    if (-not $env:npm_config_cache) { $env:npm_config_cache = Join-Path $stage 'npm-cache' }
    [IO.Directory]::CreateDirectory($env:TEMP) | Out-Null
    foreach ($relative in $inputs) {
        $to = [IO.Path]::GetFullPath((Join-Path $stage $relative))
        if (-not $to.StartsWith($stage + '\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid source path.' }
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($to)) | Out-Null
        [IO.File]::Copy((Join-Path $repo $relative), $to)
    }
    if ($UseInstalledDependencies) {
        Copy-Item -LiteralPath "$repo/node_modules" -Destination "$stage/node_modules" -Recurse
    }
    Set-Location -LiteralPath $stage
    if (-not $UseInstalledDependencies) {
        npm ci --no-audit --no-fund
        Assert-DesktopStep 'locked dependencies'
    }
    if (Test-Path -LiteralPath "$repo/resources/runtime/manifest.json") {
        # Fixed allowlist. The runtime verifier also checks all binary digests.
        foreach ($file in @('manifest.json','codex.exe','codex-code-mode-host.exe','codex-command-runner.exe','codex-windows-sandbox-setup.exe')) {
            Copy-Item -LiteralPath "$repo/resources/runtime/$file" -Destination "$stage/resources/runtime/$file"
        }
    } else {
        npm run runtime:fetch
        Assert-DesktopStep 'runtime download'
    }
    npm run runtime:check
    Assert-DesktopStep 'runtime verification'
    npm run collector:test
    Assert-DesktopStep 'collector tests'
    npm run collector:build
    Assert-DesktopStep 'Linux collectors'
    npm run notices
    Assert-DesktopStep 'notices'
    npm test
    Assert-DesktopStep 'desktop tests'
    npm run dist
    Assert-DesktopStep 'Windows installer and archive'
    npm run release:check
    Assert-DesktopStep 'artifact verification'
    npm run release:rehearse
    Assert-DesktopStep 'loopback updater rehearsal'
    Write-Output "Artifacts in $stage\release-update"
} finally {
    Pop-Location
    foreach ($name in $vars) { [Environment]::SetEnvironmentVariable($name,$original[$name]) }
}
