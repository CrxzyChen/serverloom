#requires -Version 7.2
# Assemble only the signed APK, companion and public documentation. Never
# archive a build directory, which can contain emulator and signing materials.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Packages,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedCertificate
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$source = (Get-Item -LiteralPath $Packages).FullName
$destination = [IO.Path]::GetFullPath($OutputDirectory)
$gradle = Get-Content -LiteralPath "$repo/android/app/build.gradle" -Raw
if ($gradle -notmatch "versionName\s+'([0-9]+\.[0-9]+\.[0-9]+(?:-[a-z]+\.[0-9]+)?)'") {
    throw 'Unable to determine the Android version.'
}
$version = $Matches[1]
if ($gradle -notmatch 'versionCode\s+(\d+)') { throw 'Unable to determine the Android version code.' }
$versionCode = [int]$Matches[1]
$stem = "NodeTern-Android-$version"
if ((Test-Path -LiteralPath $destination) -and (Get-ChildItem -LiteralPath $destination -Force)) {
    throw 'Use a new or empty delivery directory.'
}

$manifest = Get-Content -LiteralPath "$source/SHA256SUMS.txt"
$files = [ordered]@{}
foreach ($name in @("$stem.apk",'NodeTern-Relay.exe','THIRD-PARTY-NOTICES.txt')) {
    $inputPath = Join-Path $source $name
    $hash = (Get-FileHash -LiteralPath $inputPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($manifest -cnotcontains "$hash  $name") { throw "Build checksum mismatch for $name" }
    $files[$name] = $inputPath
}
& "$PSScriptRoot/check-android.ps1" -Apk "$source/$stem.apk" -ExpectedCertificate $ExpectedCertificate -ExpectedVersion $version -ExpectedVersionCode $versionCode -RequireCertBasename
$armName = "$stem-arm64.apk"
$armPath = Join-Path $source $armName
$armHash = (Get-FileHash -LiteralPath $armPath -Algorithm SHA256).Hash.ToLowerInvariant()
if ($manifest -cnotcontains "$armHash  $armName") { throw "Build checksum mismatch for $armName" }
& "$PSScriptRoot/check-android.ps1" -Apk $armPath -ExpectedCertificate $ExpectedCertificate -ExpectedVersion $version -ExpectedVersionCode $versionCode -RequireCertBasename -Arm64Only
$files['LICENSE'] = Join-Path $repo 'LICENSE'
$guideVersion = $version -replace '^[0-9]+\.[0-9]+\.[0-9]+-', ''
$files['README.md'] = Join-Path $repo "docs/android-$guideVersion.md"
$guide = Get-Content -LiteralPath $files['README.md'] -Raw
if (-not $guide.Contains("$stem.apk") -or -not $guide.Contains($ExpectedCertificate.ToLowerInvariant())) {
    throw 'Update the public instructions to match this APK before packaging.'
}
# Keep the offline guide and its local Android screenshots together.
$images = @([regex]::Matches($guide, 'images/android-[a-z0-9-]+\.png') |
    ForEach-Object { $_.Value } | Sort-Object -Unique)
if (!$images.Count) { throw 'Android guide is missing its screenshots.' }
foreach ($image in $images) {
    $files[$image] = Join-Path $repo "docs/$image"
}
[IO.Directory]::CreateDirectory("$destination/images") | Out-Null
$checks = [ordered]@{}
foreach ($name in $files.Keys) {
    $target = Join-Path $destination $name
    [IO.File]::Copy($files[$name], $target, $false)
    $checks[$name] = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($checks[$name] -ne (Get-FileHash -LiteralPath $files[$name] -Algorithm SHA256).Hash) {
        throw "File copy mismatch for $name"
    }
}
$hashFile = Join-Path $destination 'SHA256SUMS.txt'
$lines = foreach ($name in $checks.Keys) { $checks[$name] + '  ' + $name }
[IO.File]::WriteAllLines($hashFile, [string[]]$lines)
$checks['SHA256SUMS.txt'] = (Get-FileHash -LiteralPath $hashFile -Algorithm SHA256).Hash.ToLowerInvariant()

$zipName = "$stem-kit.zip"
$zipPath = Join-Path $destination $zipName
$archive = [IO.Compression.ZipFile]::Open($zipPath, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($name in $checks.Keys) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $archive, (Join-Path $destination $name), $name,
            [IO.Compression.CompressionLevel]::Optimal
        ) | Out-Null
    }
} finally { $archive.Dispose() }
$archive = [IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    if ($archive.Entries.Count -ne $checks.Count) { throw 'Unexpected file count.' }
    foreach ($name in $checks.Keys) {
        $entry = $archive.GetEntry($name)
        if (-not $entry) { throw "Missing entry $name" }
        $stream = $entry.Open()
        try { $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)) }
        finally { $stream.Dispose() }
        if ($digest -ne $checks[$name]) { throw "Archive checksum mismatch for $name" }
    }
} finally { $archive.Dispose() }
$zipHash = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText("$zipPath.sha256", "$zipHash  $zipName" + [Environment]::NewLine)
$universalName = "$stem.apk"
$universalHash = $checks[$universalName]
[IO.File]::WriteAllText((Join-Path $destination "$universalName.sha256"),"$universalHash  $universalName"+[Environment]::NewLine)
Write-Output "$universalHash  $universalName"
# Keep the optional phone-only APK beside the kit rather than duplicating
# the same ARM libraries inside it. Its sidecar travels with the APK.
$armOutput = Join-Path $destination $armName
[IO.File]::Copy($armPath,$armOutput,$false)
if ((Get-FileHash -LiteralPath $armOutput -Algorithm SHA256).Hash -ne $armHash) { throw "Phone APK copy failed" }
[IO.File]::WriteAllText("$armOutput.sha256","$armHash  $armName"+[Environment]::NewLine)
Write-Output "$armHash  $armName"
Write-Output "Verified $($checks.Count) packaged files"
Write-Output "$zipHash  $zipName"
