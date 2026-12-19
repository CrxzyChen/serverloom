#requires -Version 7.2
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$Installer,
    [Parameter(Mandatory)][string]$Portable,
    [Parameter(Mandatory)][string]$Product,
    [switch]$RequireSigning
)
$ErrorActionPreference = 'Stop'
$unpacked = (Get-Item -LiteralPath (Join-Path $Root 'win-unpacked')).FullName
$archive = [IO.Compression.ZipFile]::OpenRead((Get-Item -LiteralPath (Join-Path $Root $Portable)).FullName)
$seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
try {
    foreach ($entry in $archive.Entries) {
        $name = $entry.FullName
        if ($name -match '(^/|\\|:|(^|/)\.{1,2}(/|$)|//)' -or -not $seen.Add($name)) {
            throw "Invalid or duplicate portable path: $name"
        }
        if ($name.EndsWith('/')) { continue }
        $original = Get-Item -LiteralPath (Join-Path $unpacked $name)
        if ($original.Length -ne $entry.Length) { throw "Unexpected length: $name" }
        $stream = $entry.Open()
        try { $digest = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash }
        finally { $stream.Dispose() }
        if ($digest -ne (Get-FileHash -Algorithm SHA256 -LiteralPath $original.FullName).Hash) {
            throw "Portable ZIP content mismatch: $name"
        }
    }
    foreach ($required in @("$Product.exe", 'resources/app.asar', 'resources/runtime/codex.exe', 'resources/app-update.yml')) {
        if ($archive.GetEntry($required).Length -le 0) { throw "Missing portable entry: $required" }
    }
    foreach ($file in Get-ChildItem -LiteralPath $unpacked -File -Recurse -Force) {
        $relative = [IO.Path]::GetRelativePath($unpacked, $file.FullName).Replace('\', '/')
        # electron-builder stages the NSIS-only elevation helper after ZIP assembly.
        if ($relative -cne 'resources/elevate.exe' -and -not $seen.Contains($relative)) {
            throw "File omitted from portable archive: $relative"
        }
    }
} finally { $archive.Dispose() }
Write-Output "Checked portable archive against win-unpacked ($($seen.Count) entries)."

$setup = Get-AuthenticodeSignature -LiteralPath (Join-Path $Root $Installer)
$app = Get-AuthenticodeSignature -LiteralPath (Join-Path $unpacked "$Product.exe")
if ($setup.Status -eq 'NotSigned' -and $app.Status -eq 'NotSigned' -and -not $RequireSigning) {
    Write-Warning 'Unsigned pre-release. No publisher identity verified.'
} elseif ($setup.Status -ne 'Valid' -or $app.Status -ne 'Valid' -or
    $app.SignerCertificate.Thumbprint -ne $setup.SignerCertificate.Thumbprint) {
    throw 'Expected valid, matching Authenticode signatures for the application and installer.'
} else {
    Write-Output 'Verified matching Windows Authenticode signatures.'
}
