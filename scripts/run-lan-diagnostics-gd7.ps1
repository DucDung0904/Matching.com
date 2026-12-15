# PowerShell Script: Chay toan bo Kich ban Demo E2E & Do kiem Ha tang LAN (GD7)
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\run-lan-diagnostics-gd7.ps1

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot

Write-Host "======================================================================" -ForegroundColor Cyan
Write-Host " GD7 - TRIEN KHAI & KIEM THU TREN LAN THAT (WIRESHARK + IPERF3 + E2E)" -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Cyan

# 1. Hien thi bang Socket TCP/UDP hien tai (netstat -ano)
Write-Host "`n[1] Bang Socket TCP & UDP cua he thong dang hoat dong (netstat -ano):" -ForegroundColor Yellow
netstat -ano | Select-String ":(3306|5173|8080|8888|8889|9001|9002|9101|9102|9201|9202|9301|9302)\s+"

# 2. Bien dich & Chay Kich ban Demo E2E + Benchmark So sanh TCP vs UDP
$agentDir = Join-Path $projectRoot "peer-agent"
$classesDir = Join-Path $agentDir "target\classes"
$javaFiles = Get-ChildItem -Path (Join-Path $agentDir "src\main\java") -Filter "*.java" -Recurse | ForEach-Object { $_.FullName }

Write-Host "`n[2] Bien dich va chay Kich ban E2E + So sanh dinh luong TCP vs UDP..." -ForegroundColor Yellow
& javac -encoding UTF-8 -d $classesDir $javaFiles (Join-Path $PSScriptRoot "LanFullE2EDemoAndBenchmark.java")
& java -cp $classesDir LanFullE2EDemoAndBenchmark

# 3. Kiem tra iperf3 CLI neu co cai tren may
if (Get-Command iperf3 -ErrorAction SilentlyContinue) {
    Write-Host "`n[3] Phat hien iperf3 CLI tren he thong! Ban co the chay:" -ForegroundColor Green
    Write-Host "    - Tren Laptop (Server): iperf3 -s" -ForegroundColor White
    Write-Host "    - Tren May 2 (Client) : iperf3 -c 172.20.10.2 -t 5        (Do TCP)" -ForegroundColor White
    Write-Host "    - Tren May 2 (Client) : iperf3 -c 172.20.10.2 -u -b 100M  (Do UDP)" -ForegroundColor White
}
