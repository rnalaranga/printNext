$ErrorActionPreference = "Stop"

$instDir = $PSScriptRoot
$rootDir = (Get-Item $instDir).Parent.FullName
$staging = Join-Path $instDir "staging"

Write-Host "=== 1. Preparing Staging Directory ===" -ForegroundColor Cyan
if (Test-Path $staging) { Remove-Item $staging -Recurse -Force }
New-Item -ItemType Directory -Force -Path $staging, (Join-Path $staging "web"), (Join-Path $staging "scripts") | Out-Null

Write-Host "=== 2. Building Fat JAR (rr-secure-print-api) ===" -ForegroundColor Cyan
Push-Location $rootDir
try {
    & mvn -pl rr-secure-print-api package -DskipTests "-Dspring-boot.repackage.classifier=exec"
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}
$execJar = Join-Path $rootDir "rr-secure-print-api\target\rr-secure-print-api-1.0.0-SNAPSHOT-exec.jar"
if (-not (Test-Path $execJar)) {
    $execJar = Join-Path $rootDir "rr-secure-print-api\target\rr-secure-print-api-1.0.0-SNAPSHOT.jar"
}
Copy-Item $execJar (Join-Path $staging "rr-secure-print-api.jar") -Force

Write-Host "=== 3. Building Embedded Java 21 JRE via jlink ===" -ForegroundColor Cyan
$jreDest = Join-Path $staging "jre"
& jlink `
    --add-modules java.base,java.logging,java.xml,java.sql,java.naming,java.desktop,java.management,java.security.jgss,java.instrument,java.net.http,jdk.crypto.ec,jdk.unsupported `
    --strip-debug --no-man-pages --no-header-files --compress=zip-6 `
    --output $jreDest
if ($LASTEXITCODE -ne 0) { throw "jlink failed with exit code $LASTEXITCODE" }

Write-Host "=== 4. Staging Web & Scripts ===" -ForegroundColor Cyan
Copy-Item (Join-Path $rootDir "rr-secure-print-web\*") (Join-Path $staging "web") -Recurse -Force
Copy-Item (Join-Path $rootDir "scripts\*") (Join-Path $staging "scripts") -Recurse -Force

Write-Host "=== 5. Compiling Windows EXE Installer via Inno Setup ===" -ForegroundColor Cyan
$iscc = @("C:\Program Files\Inno Setup 7\ISCC.exe", "C:\Program Files (x86)\Inno Setup 6\ISCC.exe", "C:\Program Files\Inno Setup 6\ISCC.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) { throw "ISCC.exe not found! Install Inno Setup first." }

& $iscc (Join-Path $instDir "nexPrint-Setup.iss")
if ($LASTEXITCODE -ne 0) { throw "Inno Setup compilation failed with exit code $LASTEXITCODE" }

Write-Host "=== DONE! Installer created in installer\dist\ ===" -ForegroundColor Green
Get-ChildItem (Join-Path $instDir "dist") -Filter "*.exe" | Select-Object Name, Length, FullName | Format-Table -AutoSize
