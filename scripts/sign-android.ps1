#requires -Version 7.2
# Run only on the Windows account that owns the signing key. Nothing is stored
# under the project, placed on the command line, or exposed to the Gradle daemon.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [Parameter(Mandatory)][string]$OutputApk,
    [switch]$InitializeSigning,
    [switch]$UseCertBasename,
    [string]$BuildTools = (Join-Path $env:ANDROID_HOME 'build-tools/36.0.0')
)

$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'This helper requires Windows CurrentUser DPAPI.' }
$inputFile = (Get-Item -LiteralPath $Apk).FullName
$outputFile = [IO.Path]::GetFullPath($OutputApk)
if (Test-Path -LiteralPath $outputFile) { throw 'Choose a new output filename. A signed APK already exists there.' }
if ([IO.Path]::GetExtension($outputFile) -ne '.apk') { throw 'Output must be an APK.' }
[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($outputFile)) | Out-Null
$keytool = (Get-Item -LiteralPath (Join-Path $env:JAVA_HOME 'bin/keytool.exe')).FullName
$signer = (Get-Item -LiteralPath (Join-Path $BuildTools 'apksigner.bat')).FullName
$zipalign = (Get-Item -LiteralPath (Join-Path $BuildTools 'zipalign.exe')).FullName
& $zipalign -c -P 16 4 $inputFile
if ($LASTEXITCODE) { throw 'Input APK is not 16 KiB aligned.' }

$signDir = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'ServerLoomSigning/Android'
$store = Join-Path $signDir 'serverloom-android.p12'
$sealed = Join-Path $signDir 'password.dpapi'
$aliasName = 'serverloom-android'
$prior = $env:LOOM_SIGN_PASSWORD
$secret = $null
try {
    $hasKey = Test-Path -LiteralPath $store
    $hasSecret = Test-Path -LiteralPath $sealed
    if ($hasKey -ne $hasSecret) { throw 'The signing identity is incomplete. Recover the original pair before continuing.' }
    if (-not $hasKey) {
        if (-not $InitializeSigning) { throw 'No signing key available. Use -InitializeSigning only for the first build of a new app.' }
        [IO.Directory]::CreateDirectory($signDir) | Out-Null
        $env:LOOM_SIGN_PASSWORD = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        $secret = ConvertTo-SecureString -String $env:LOOM_SIGN_PASSWORD -AsPlainText -Force
        $protected = ConvertFrom-SecureString -SecureString $secret
        $handle = [IO.File]::Open($sealed, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try {
            $encoded = [Text.Encoding]::ASCII.GetBytes($protected)
            $handle.Write($encoded, 0, $encoded.Length)
            $handle.Flush($true)
        } finally { $handle.Dispose() }
        & $keytool -genkeypair -alias $aliasName -keyalg RSA -keysize 4096 -validity 10950 -dname 'CN=ServerLoom Android,O=ServerLoom' -storetype PKCS12 -keystore $store -storepass:env LOOM_SIGN_PASSWORD -keypass:env LOOM_SIGN_PASSWORD
        if ($LASTEXITCODE) { throw 'Unable to create the initial Android signing key.' }
    } else {
        $secret = ConvertTo-SecureString -String ([IO.File]::ReadAllText($sealed))
        $env:LOOM_SIGN_PASSWORD = [Net.NetworkCredential]::new('', $secret).Password
    }
    # A compatibility build can use META-INF/CERT.{SF,RSA} with the same key.
    # Keep the original basename by default so existing builds are reproducible.
    $schemes = @('--v1-signing-enabled','true','--v2-signing-enabled','true',
                 '--v3-signing-enabled','true','--v4-signing-enabled','false')
    if ($UseCertBasename) { $schemes += @('--v1-signer-name','CERT') }
    & $signer sign --ks $store --ks-key-alias $aliasName --ks-pass env:LOOM_SIGN_PASSWORD --key-pass env:LOOM_SIGN_PASSWORD @schemes --out $outputFile $inputFile
    if ($LASTEXITCODE) { throw 'APK signing failed.' }
} finally {
    $env:LOOM_SIGN_PASSWORD = $prior
    if ($null -ne $secret) { $secret.Dispose() }
}
& $signer verify --verbose --print-certs $outputFile
if ($LASTEXITCODE) { throw 'APK signature verification failed.' }
& $zipalign -c -P 16 4 $outputFile
if ($LASTEXITCODE) { throw 'Signed APK is not 16 KiB aligned.' }
Get-FileHash -LiteralPath $outputFile -Algorithm SHA256
