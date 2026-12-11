# printNext - Production 24/7 Resilient Runner
# Restarts automatically if the server exits or is killed

param(
    [int]$Port = 8080
)

$scriptDir = $PSScriptRoot
$rootDir = (Get-Item $scriptDir).Parent.FullName
$jarPath = Join-Path $rootDir "rr-secure-print-api\target\rr-secure-print-api-1.0.0-SNAPSHOT.jar"

if (-not (Test-Path $jarPath)) {
    Write-Error "Could not find $jarPath. Please build the project first."
    exit 1
}

# Single-instance guard: prevent duplicate crash-looping runners on the same port
$existingRunner = Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
    Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -like "*run-printnext-production.ps1*" -and $_.CommandLine -like "*$Port*" }
if ($existingRunner) {
    Write-Warning "Another run-printnext-production.ps1 instance is already running for port $Port (PID $($existingRunner.ProcessId -join ', ')). Exiting."
    exit 1
}

$portInUse = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
if ($portInUse) {
    Write-Warning "Port $Port is already in use by PID $($portInUse.OwningProcess -join ', '). Exiting."
    exit 1
}

Write-Host "==========================================================" -ForegroundColor Green
Write-Host "    printNext - 24/7 High-Availability Service Runner      " -ForegroundColor Green
Write-Host "==========================================================" -ForegroundColor Green
Write-Host " Port:          $Port" -ForegroundColor Cyan
Write-Host " JAR:           $jarPath" -ForegroundColor Cyan
Write-Host " Auto-Restart:  ENABLED" -ForegroundColor Yellow
Write-Host " Spool Monitor: AUTO-SUPERVISED" -ForegroundColor Yellow
Write-Host " Startup Sweep: ALL TOSHIBA MFPs AUTO-LOCKED" -ForegroundColor Yellow
Write-Host "----------------------------------------------------------" -ForegroundColor Gray

# Ensure Windows Spool Monitor daemon is running in background
$spoolProc = Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -like "*start-spool-monitor.ps1*" }
if (-not $spoolProc) {
    Write-Host "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] Starting background Windows Spool Monitor..." -ForegroundColor Green
    Start-Process powershell -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$scriptDir\start-spool-monitor.ps1`"" -WindowStyle Hidden
} else {
    Write-Host "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] Windows Spool Monitor is already running." -ForegroundColor Green
}

while ($true) {
    Write-Host "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] Starting printNext server process..." -ForegroundColor White
    try {
        & java -Xms256m -Xmx1024m -jar $jarPath "--server.port=$Port"
    } catch {
        Write-Warning "printNext server terminated with error: $_"
    }
    Write-Warning "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] printNext server stopped. Restarting in 5 seconds (Press Ctrl+C to stop)..."
    Start-Sleep -Seconds 5
}
