# PowerShell Script: Cap nhat IP LAN va khoi chay React Vite Frontend (GD2)
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\start-frontend.ps1

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " KHOI DONG FRONTEND REACT VITE (GD2 - LAN 0.0.0.0:5173)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

# 1. Cap nhat IP LAN hien tai vao .env.development
& (Join-Path $PSScriptRoot "detect-lan-env.ps1")

# 2. Cai dat npm dependencies neu chua co node_modules
$frontendDir = Join-Path $projectRoot "matching-frontend"
Set-Location $frontendDir

if (-not (Test-Path (Join-Path $frontendDir "node_modules"))) {
    Write-Host "[+] Dang cai dat thu vien npm (React, Vite, Axios, @stomp/stompjs)..." -ForegroundColor Yellow
    npm.cmd install
}

Write-Host "[+] Dang khoi chay Vite Dev Server tren 0.0.0.0:5173..." -ForegroundColor Cyan
npm.cmd run dev
