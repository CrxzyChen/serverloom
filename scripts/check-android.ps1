#requires -Version 7.2
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$BuildTools = (Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'),
    [string]$ExpectedCertificate,
    [string]$ExpectedVersion,
    [int]$ExpectedVersionCode,
    [switch]$RequireCertBasename,
    [switch]$Arm64Only
)
$ErrorActionPreference = 'Stop'
$file = (Get-Item -LiteralPath $Apk).FullName
function Get-ApkSigningCertificate([int]$Scheme, [string[]]$SdkRange = @()) {
    $verified = & "$BuildTools/apksigner.bat" verify --verbose --print-certs @SdkRange $file
    if ($LASTEXITCODE -or -not ($verified -match "^Verified using v$Scheme scheme .*: true$")) {
        throw "APK signature v$Scheme verification failed."
    }
    # Build Tools 36 uses "Signer #1", while 37 identifies the verified scheme.
    $lines = @($verified -match 'certificate SHA-256 digest:')
    $pattern = "^(?:Signer #1|V$Scheme(?:\.0)? Signer:) certificate SHA-256 digest: ([a-f0-9]{64})$"
    if ($verified -notcontains 'Number of signers: 1' -or $lines.Count -ne 1 -or $lines[0] -notmatch $pattern) {
        throw "Expected one signing identity for v$Scheme."
    }
    return $Matches[1].ToLowerInvariant()
}

# The manifest's minSdk 29 selects v3 alone. Probe the older schemes separately
# so a missing JAR signature or a different certificate cannot go unnoticed.
$signingKey = Get-ApkSigningCertificate 3
if ($ExpectedCertificate -and $signingKey -ne $ExpectedCertificate) { throw 'Unexpected signing certificate.' }
if ((Get-ApkSigningCertificate 2 @('--min-sdk-version','24','--max-sdk-version','27')) -ne $signingKey -or
    (Get-ApkSigningCertificate 1 @('--min-sdk-version','23','--max-sdk-version','23')) -ne $signingKey) {
    throw 'APK signature schemes use different signing identities.'
}
Write-Output 'Verified APK signatures v1, v2 and v3 with one certificate'
Write-Output "Certificate SHA256 $signingKey"
& "$BuildTools/zipalign.exe" -c -P 16 4 $file
if ($LASTEXITCODE) { throw 'APK alignment check failed.' }
$info = & "$BuildTools/aapt.exe" dump badging $file
if ($LASTEXITCODE -or -not ($info -match "^package: name='dev.serverloom.android' ") -or
    -not ($info -cmatch "^application-label:'NodeTern'$") -or
    -not ($info -cmatch "^application-label-zh:'巡燕'$") -or
    ($info -cmatch "^application-label-zh[^:]*:(?!'巡燕'$)") -or
    -not ($info -match "^launchable-activity: name='dev.serverloom.android.MainActivity'") -or
    -not ($info -match "^sdkVersion:'29'") -or -not ($info -match "^targetSdkVersion:'37'") -or
    ($info -match '^application-debuggable|android.permission.(MANAGE_EXTERNAL_STORAGE|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|REQUEST_INSTALL_PACKAGES|QUERY_ALL_PACKAGES)')) {
    throw 'Unexpected release package, SDK, app name, launcher, permissions or build type.'
}
if ($ExpectedVersion -and -not ($info -match ("^package: .* versionName='" + [regex]::Escape($ExpectedVersion) + "'"))) {
    throw 'Version in AndroidManifest.xml does not match the expected release version.'
}
if ($ExpectedVersionCode -and -not ($info -match "^package: .* versionCode='$ExpectedVersionCode'")) {
    throw 'Version code in AndroidManifest.xml does not match the expected build number.'
}
$manifest = & "$BuildTools/aapt2.exe" dump xmltree $file --file AndroidManifest.xml
if ($LASTEXITCODE -or -not $manifest -or ($manifest -match 'TestTreeProvider|\.testtree\b|android\.permission\.MANAGE_DOCUMENTS')) {
    throw 'Cannot verify release manifest or found a debug document provider.'
}
$info | Where-Object { $_ -match '^(package:|sdkVersion:|targetSdkVersion:|native-code:)' }

function Assert-AndroidLibrary([IO.Compression.ZipArchiveEntry]$Entry) {
    $stream = $Entry.Open()
    try {
        $header = [byte[]]::new(4096)
        $used = 0
        while ($used -lt $header.Length) {
            $n = $stream.Read($header, $used, $header.Length-$used)
            if ($n -le 0) { throw 'Truncated ELF header.' }
            $used += $n
        }
    } finally { $stream.Dispose() }
    if ([BitConverter]::ToUInt32($header, 0) -ne 0x464c457f -or $header[4] -ne 2 -or $header[5] -ne 1) {
        throw 'Expected a little-endian ELF64 library.'
    }
    $machine = [BitConverter]::ToUInt16($header,18)
    if (($Entry.FullName.StartsWith('lib/arm64-v8a/') -and $machine -ne 183) -or
        ($Entry.FullName.StartsWith('lib/x86_64/') -and $machine -ne 62)) { throw 'Incorrect library architecture.' }
    $start = [BitConverter]::ToUInt64($header, 32)
    $stride = [BitConverter]::ToUInt16($header, 54)
    $count = [BitConverter]::ToUInt16($header, 56)
    $loads = 0
    for ($i=0; $i -lt $count; $i++) {
        $position = [int]($start + $stride*$i)
        if ([BitConverter]::ToUInt32($header, $position) -ne 1) { continue }
        $loads++
        $align = [BitConverter]::ToUInt64($header, $position+48)
        $offset = [BitConverter]::ToUInt64($header, $position+8)
        $vaddr = [BitConverter]::ToUInt64($header, $position+16)
        if ($align -lt 16384 -or ($offset % 16384) -ne ($vaddr % 16384)) {
            throw "Incompatible load segment in $($Entry.FullName)"
        }
    }
    if ($loads -eq 0) { throw 'No loadable segment.' }
    Write-Output "16 KiB compatible ELF  $($Entry.FullName)  ($loads segments)"
}

$archive = [IO.Compression.ZipFile]::OpenRead($file)
try {
    $paths = $archive.Entries.FullName
    if ($RequireCertBasename -and ($paths -cnotcontains 'META-INF/CERT.SF' -or $paths -cnotcontains 'META-INF/CERT.RSA')) {
        throw 'Missing expected JAR signature filenames for installer compatibility.'
    }
    if ($paths -match '(\.servers|\.slpair|\.pem|\.dpapi|\.p12|\.key|\.cer|\.jks|\.vault)$|^assets/(?:test|fixture|isolated)|google-services\.json') {
        throw 'Unexpected credential or test fixture in APK.'
    }
    if ($paths -match '/(?:libcodex|libslssl|libslcrypto)\.so$|^assets/(?:codex/|.*models\.json$)') {
        throw 'Unexpected standalone engine in APK.'
    }
    foreach ($path in 'assets/cmr/NOTICE.txt','assets/cmr/CODEX-NOTICE.txt','assets/cmr/Apache-2.0.txt') {
        if (!$archive.GetEntry($path)) { throw "Missing CMR notice $path" }
    }
    $abis = @('arm64-v8a')
    if (-not $Arm64Only) { $abis += 'x86_64' }
    $found = @($paths | Where-Object { $_ -match '^lib/[^/]+/[^/]+\.so$' } | ForEach-Object { $_.Split('/')[1] } | Sort-Object -Unique)
    if (($found -join ',') -cne ($abis -join ',')) { throw "Unexpected release ABI set: $($found -join ',')" }
    $entries = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($path in $paths) {
        if (-not $entries.Add($path)) { throw 'Duplicate entries in release package.' }
    }
    foreach ($abi in $abis) {
        if ($archive.GetEntry("lib/$abi/libgojni.so").Length -lt 1024) { throw "Missing mobilecore for $abi" }
    }
    foreach ($path in @('assets/terminal.html','assets/terminal.js',
        'assets/generated/xterm.js','assets/generated/xterm.css','assets/generated/addon-fit.js','assets/generated/addon-search.js',
        'assets/generated/terminal-licenses.txt','assets/generated/licenses.txt')) {
        if ($archive.GetEntry($path).Length -lt 50) { throw "Missing release entry $path" }
    }
    foreach ($entry in $archive.Entries) {
        if ($entry.FullName.EndsWith('.so')) { Assert-AndroidLibrary $entry }
    }
    $lock = Get-Content -LiteralPath "$PSScriptRoot/../android/cmr.lock.json" -Raw | ConvertFrom-Json -AsHashtable
    $evidence = @{
        'assets/cmr/NOTICE.txt' = "OpenAI Codex CLI $($lock.coreVersion) "
        'assets/generated/licenses.txt' = "Codex Mobile Runtime $($lock.version) · SHA-256 $($lock.sha256)"
    }
    foreach ($path in $evidence.Keys) {
        $reader = [IO.StreamReader]::new($archive.GetEntry($path).Open())
        try {
            if (!$reader.ReadToEnd().Contains($evidence[$path])) { throw "Unexpected runtime identity in $path" }
        } finally { $reader.Dispose() }
    }
    foreach ($abi in $abis) {
        foreach ($pair in $lock.abis[$abi].GetEnumerator()) {
            $name = "lib/$abi/" + $pair.Key
            $entry = $archive.GetEntry($name)
            if (-not $entry -or @($paths | Where-Object { $_ -ceq $name }).Count -ne 1) { throw "Missing or duplicate $name" }
            $stream = $entry.Open()
            try { $hash = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash }
            finally { $stream.Dispose() }
            if ($hash -ne $pair.Value) { throw "Unexpected runtime binary $name" }
        }
        Write-Output "Verified CMR $($lock.version) for $abi"
    }
} finally { $archive.Dispose() }
Write-Output ('APK SHA256 ' + (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant())
