#requires -Version 7.2
# Builds the Android application and Windows relay from the same checkout.
[CmdletBinding()]
param(
    [string]$WorkDir,
    [string]$Gradle,
    [string]$CmrSdkDir = $env:CMR_SDK_DIR,
    [switch]$DebugOnly,
    [switch]$Sign,
    [switch]$InitializeSigning
)
$ErrorActionPreference='Stop'
if (-not $IsWindows) { throw 'This build entry point creates the Windows companion as well as the Android APK.' }
if ($DebugOnly -and ($Sign -or $InitializeSigning)) { throw 'Debug-only builds cannot use release signing.' }
if ($InitializeSigning -and -not $Sign) { throw '-InitializeSigning requires -Sign.' }
$repo = Split-Path -Parent $PSScriptRoot
$spaceArgs = @('plan','android')
if ($WorkDir) { $spaceArgs += [IO.Path]::GetFullPath($WorkDir) }
$stage = node "$PSScriptRoot/build-space.mjs" @spaceArgs
if ($LASTEXITCODE -or -not $stage) { throw 'Android build space check failed.' }
if ((Test-Path -LiteralPath $stage) -or $stage -match '[^\x00-\x7F]') {
    throw 'Choose a new, short ASCII work directory outside the repository.'
}
if ($stage.StartsWith($repo + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Use a directory outside this checkout.' }
if (-not $env:ANDROID_HOME -or -not $env:JAVA_HOME) { throw 'Set ANDROID_HOME and JAVA_HOME.' }
if (-not $CmrSdkDir) { throw 'Set CMR_SDK_DIR or specify -CmrSdkDir with the pinned CMR SDK directory.' }
$CmrSdkDir = (Get-Item -LiteralPath $CmrSdkDir).FullName
$cmr = Get-Content -LiteralPath "$repo/android/cmr.lock.json" -Raw | ConvertFrom-Json
if ($cmr.development -eq $true -and -not $DebugOnly) { throw 'The pinned development CMR build requires -DebugOnly.' }
$cmrAar = Join-Path $CmrSdkDir $cmr.artifact
if ((Get-FileHash -LiteralPath $cmrAar -Algorithm SHA256).Hash -ne $cmr.sha256) { throw 'Unexpected CMR runtime AAR.' }
if ($cmr.development -eq $true) {
    $cmrPublicApi = Join-Path $CmrSdkDir 'api.txt'
    if ((Get-FileHash -LiteralPath $cmrPublicApi -Algorithm SHA256).Hash -ne $cmr.publicApiSha256) { throw 'Unexpected CMR public API.' }
}
$ndk = Join-Path $env:ANDROID_HOME 'ndk/29.0.14206865'
if ($DebugOnly -and !(Test-Path -LiteralPath $ndk) -and $env:ANDROID_NDK_HOME) {
    $ndk = (Get-Item -LiteralPath $env:ANDROID_NDK_HOME).FullName
    if (!(Select-String -LiteralPath "$ndk/source.properties" -Pattern '^Pkg\.Revision\s*=\s*29\.0\.14206865\s*$' -Quiet)) {
        throw 'The debug build also requires NDK 29.0.14206865.'
    }
}
foreach ($file in @("$ndk/source.properties","$env:ANDROID_HOME/build-tools/36.0.0/apksigner.bat","$env:JAVA_HOME/bin/java.exe","$repo/node_modules/@xterm/xterm/package.json")) {
    if (-not (Test-Path -LiteralPath $file)) { throw "Missing build dependency $file" }
}
function Assert-AndroidStep([string]$Name) {
    if ($LASTEXITCODE -ne 0) { throw "Failed step $Name ($LASTEXITCODE)" }
}
$vars = @('ANDROID_NDK_HOME','ANDROID_SDK_ROOT','GOTOOLCHAIN','GOSUMDB','GOBIN','PATH','TEMP','TMP','GOCACHE','CMR_SDK_DIR')
$original = @{}
foreach($name in $vars){ $original[$name] = [Environment]::GetEnvironmentVariable($name) }
Push-Location -LiteralPath $repo
try {
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:ANDROID_NDK_HOME = $ndk
    $env:GOTOOLCHAIN = 'go1.26.8'
    $env:GOSUMDB = 'sum.golang.org'
    $env:GOBIN = Join-Path $stage 'tools'
    $env:PATH = $env:GOBIN + ';' + $env:PATH
    $project = Join-Path $stage 'android'
    $app = Join-Path $project 'app'
    $out = Join-Path $stage 'packages'
    $env:TEMP = Join-Path $stage 'temp'
    $env:TMP = $env:TEMP
    if (-not $env:GOCACHE) { $env:GOCACHE = Join-Path $stage 'go-cache' }
    foreach ($dir in @($env:GOBIN,"$app/libs",$out,$env:TEMP)) { [IO.Directory]::CreateDirectory($dir) | Out-Null }
    # Never feed device fixtures, ignored SDK settings, local credentials or an
    # old generated binding to a release build.
    $inputs = @(git -c core.quotePath=false ls-files --cached --others --exclude-standard -- android/)
    Assert-AndroidStep 'source manifest'
    foreach ($relative in $inputs) {
        if ($relative -notmatch '^android/' -or $relative -match '(^|/)\.\.(/|$)') { throw 'Invalid source path.' }
        $to = Join-Path $stage $relative
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($to)) | Out-Null
        Copy-Item -LiteralPath (Join-Path $repo $relative) -Destination $to
    }
    if ($DebugOnly) { node scripts/check-android-cmr.mjs }
    else { node scripts/check-android-cmr.mjs --release }
    Assert-AndroidStep 'CMR boundary'
    node scripts/privacy-check.mjs
    Assert-AndroidStep 'privacy'
    go -C mobilecore mod verify
    Assert-AndroidStep 'Go module integrity'
    go -C mobilecore test -mod=readonly -count=1 -timeout 120s ./...
    Assert-AndroidStep 'Go tests'
    go -C mobilecore install -mod=readonly golang.org/x/mobile/cmd/gobind golang.org/x/mobile/cmd/gomobile
    Assert-AndroidStep 'Go mobile tools'
    if (!$DebugOnly) {
        go -C mobilecore build -mod=readonly -trimpath -buildvcs=false -ldflags '-s -w -buildid=' -o "$out/NodeTern-Relay.exe" ./cmd/relay
        Assert-AndroidStep 'Windows relay'
    }
    Push-Location -LiteralPath "$repo/mobilecore"
    try {
        & "$env:GOBIN/gomobile.exe" bind '-target=android/arm64,android/amd64' -androidapi=29 -trimpath -ldflags '-s -w -buildid=' -o "$app/libs/mobilecore.aar" .
        Assert-AndroidStep 'Go AAR'
    } finally { Pop-Location }
    node scripts/android-assets.mjs "$app/src/main/assets/generated"
    Assert-AndroidStep 'offline terminal'
    # Stage exactly the verified SDK. This project never downloads or patches a model engine.
    $env:CMR_SDK_DIR = Join-Path $app 'libs'
    [IO.File]::Copy($cmrAar, (Join-Path $env:CMR_SDK_DIR $cmr.artifact), $false)
    if ($cmr.development -eq $true) {
        [IO.File]::Copy($cmrPublicApi, (Join-Path $env:CMR_SDK_DIR 'api.txt'), $false)
    }
    $zip = [IO.Compression.ZipFile]::OpenRead($cmrAar)
    try {
        foreach ($notice in 'NOTICE.txt','CODEX-NOTICE.txt','Apache-2.0.txt') {
            $entry = $zip.GetEntry("assets/cmr/$notice")
            if (-not $entry) { throw "Missing CMR notice $notice" }
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, "$stage/$notice")
        }
    } finally { $zip.Dispose() }
    if (-not $Gradle) { $Gradle = Join-Path $project 'gradlew.bat' }
    & $Gradle -p $project --console=plain :app:runtimeLibraries
    Assert-AndroidStep 'runtime dependency list'
    node scripts/android-notices.mjs $app
    Assert-AndroidStep 'notices'
    if ($DebugOnly) {
        & $Gradle -p $project --console=plain :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
        Assert-AndroidStep 'Android tests and debug builds'
        $apk = "$app/build/outputs/apk/debug/app-debug.apk"
        Copy-Item -LiteralPath $apk -Destination "$out/NodeTern-debug.apk"
        Write-Output "Debug APK in $out. Test APK stays in the build tree."
        return
    }
    & $Gradle -p $project --console=plain '-PserverloomAbiPackages=true' :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
    Assert-AndroidStep 'Android tests and release'
    $release = "$app/build/outputs/apk/release"
    $metadata = Get-Content -LiteralPath "$release/output-metadata.json" -Raw | ConvertFrom-Json
    foreach ($abi in @('universal','arm64-v8a')) {
        $matchesAbi = @($metadata.elements | Where-Object {
            if ($abi -eq 'universal') { $_.filters.Count -eq 0 }
            else { $_.filters.Count -eq 1 -and $_.filters[0].filterType -eq 'ABI' -and $_.filters[0].value -eq $abi }
        })
        if ($matchesAbi.Count -ne 1) { throw "Missing release variant $abi" }
        $item = $matchesAbi[0]
        $unsigned = Join-Path $release $item.outputFile
        $stem = 'NodeTern-Android-' + $item.versionName
        $arm = $abi -eq 'arm64-v8a'
        if ($arm) { $stem += '-arm64' }
        if ($Sign) {
            & "$PSScriptRoot/sign-android.ps1" -Apk $unsigned -OutputApk "$out/$stem.apk" -UseCertBasename -InitializeSigning:($InitializeSigning -and -not $arm)
            & "$PSScriptRoot/check-android.ps1" -Apk "$out/$stem.apk" -ExpectedVersion $item.versionName -ExpectedVersionCode $item.versionCode -RequireCertBasename -Arm64Only:$arm
        } else {
            Copy-Item -LiteralPath $unsigned -Destination "$out/$stem-unsigned.apk"
        }
    }
    $notices = @('licenses.txt','terminal-licenses.txt') | ForEach-Object {
        [IO.File]::ReadAllText((Join-Path "$app/src/main/assets/generated" $_))
    }
    [IO.File]::WriteAllText("$out/THIRD-PARTY-NOTICES.txt", ($notices -join [Environment]::NewLine))
    $hashes = Get-ChildItem -LiteralPath $out -File | Sort-Object Name | ForEach-Object {
        (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' + $_.Name
    }
    [IO.File]::WriteAllLines("$out/SHA256SUMS.txt", [string[]]$hashes)
    Write-Output "Artifacts in $out"
} finally {
    Pop-Location
    foreach($name in $vars){ [Environment]::SetEnvironmentVariable($name,$original[$name]) }
}
