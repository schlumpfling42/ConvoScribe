# Creates the "upload key" that signs ConvoScribe for Google Play.
# Run it yourself in a terminal:   .\tools\create-upload-key.ps1
# keytool asks you to choose a password. Remember it (a password manager is ideal).
#
# Keep the .jks file and its password safe and private, and never commit them
# to git. If you lose them, Google Play support can reset the upload key, but
# it takes a few days.

param([string]$KeyStore = (Join-Path $HOME "convoscribe-upload.jks"))

$ErrorActionPreference = "Stop"

# Find keytool: JAVA_HOME, then the JDK set up for this project, then PATH.
$candidates = @()
if ($env:JAVA_HOME) { $candidates += Join-Path $env:JAVA_HOME "bin\keytool.exe" }
$candidates += Get-ChildItem "$PSScriptRoot\..\..\.android-tools\jdk-*\bin\keytool.exe" -ErrorAction SilentlyContinue |
    ForEach-Object FullName
$onPath = Get-Command keytool -ErrorAction SilentlyContinue
if ($onPath) { $candidates += $onPath.Source }
$keytool = $candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $keytool) { throw "keytool not found. Install a JDK (17 or newer) or set JAVA_HOME." }

if (Test-Path $KeyStore) {
    Write-Host "A key already exists at $KeyStore - not overwriting it." -ForegroundColor Yellow
} else {
    Write-Host "Creating upload key at $KeyStore"
    Write-Host "keytool will now ask for a password (at least 6 characters), twice." -ForegroundColor Cyan
    & $keytool -genkeypair -v -storetype PKCS12 -keystore $KeyStore -alias upload `
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ConvoScribe upload key"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed." }
}

$b64File = "$KeyStore.base64.txt"
[Convert]::ToBase64String([IO.File]::ReadAllBytes($KeyStore)) | Set-Content -NoNewline -Encoding ascii $b64File

Write-Host ""
Write-Host "Done. Now add two secrets on GitHub:" -ForegroundColor Green
Write-Host "  repo -> Settings -> Secrets and variables -> Actions -> New repository secret"
Write-Host "  1. CONVOSCRIBE_KEYSTORE_BASE64 = the whole content of $b64File"
Write-Host "  2. CONVOSCRIBE_STORE_PASSWORD  = the password you just chose"
Write-Host ""
Write-Host "Then delete $b64File (the .jks itself stays as your backup)."
