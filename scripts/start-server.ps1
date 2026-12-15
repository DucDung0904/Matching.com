# PowerShell Script: Tu dong bat MySQL (XAMPP) va khoi chay Spring Boot Server (GD1)
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\start-server.ps1

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " KHOI DONG SERVER TRUNG TAM SPRING BOOT (GD1 - LAN 0.0.0.0)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

# 1. Kiem tra MySQL port 3306
$mysqlListening = netstat -ano | Select-String ":3306\s+.*LISTENING"
if (-not $mysqlListening) {
    $xamppMysql = "C:\xampp\mysql\bin\mysqld.exe"
    if (Test-Path $xamppMysql) {
        Write-Host "[+] MySQL (3306) chua chay -> Dang khoi dong C:\xampp\mysql\bin\mysqld.exe ..." -ForegroundColor Yellow
        Start-Process -FilePath $xamppMysql -ArgumentList '--defaults-file="C:\xampp\mysql\bin\my.ini" --standalone' -WindowStyle Hidden
        Start-Sleep -Seconds 3
        Write-Host "[OK] Da khoi dong MySQL Server (XAMPP) tren cong TCP 3306!" -ForegroundColor Green
    } else {
        Write-Warning "Khong tim thay MySQL dang chay tren cong 3306. Hay bat MySQL trong XAMPP Control Panel!"
    }
} else {
    Write-Host "[OK] MySQL Server dang lang nghe tren cong TCP 3306." -ForegroundColor Green
}

# 2. Cap nhat IP LAN hien tai
& (Join-Path $PSScriptRoot "detect-lan-env.ps1")

# 3. Chay Spring Boot Server bang Maven Wrapper (mvnw.cmd)
Set-Location (Join-Path $projectRoot "matching-server")
Write-Host "[+] Dang bien dich va khoi chay Spring Boot Server tren 0.0.0.0:8080 (TCP) va 8888/8889 (UDP)..." -ForegroundColor Cyan
.\mvnw.cmd spring-boot:run
