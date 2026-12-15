# PowerShell Script: Bien dich va khoi chay Java 17 Peer Agent (Local-First SQLite + Outbox + Batch Sync)
# Cach chay:
#   - Chay ca Agent A (Laptop) va Agent B (Dien thoai Bridge):
#     powershell -ExecutionPolicy Bypass -File .\scripts\start-agents.ps1
#   - Hoac chay rieng Agent A / Agent B:
#     powershell -ExecutionPolicy Bypass -File .\scripts\start-agents.ps1 -Mode A
#     powershell -ExecutionPolicy Bypass -File .\scripts\start-agents.ps1 -Mode B

param(
    [ValidateSet("DUAL", "A", "B")]
    [string]$Mode = "DUAL"
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " KHOI DONG JAVA 17 PEER AGENT (SQLITE LOCAL-FIRST & P2P)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

# 1. Cap nhat IP LAN hien tai vao agent-a.properties va agent-b.properties
& (Join-Path $PSScriptRoot "detect-lan-env.ps1")

# 2. Bien dich Peer Agent & tai dependency (sqlite-jdbc) bang Maven Wrapper
$agentDir = Join-Path $projectRoot "peer-agent"
$mvnw = Join-Path $projectRoot "mvnw.cmd"
Write-Host "[+] Dang bien dich Peer Agent & dong bo thu vien SQLite (mvnw compile)..." -ForegroundColor Yellow
Set-Location $projectRoot
& $mvnw -f (Join-Path $agentDir "pom.xml") compile -q
if ($LASTEXITCODE -ne 0) {
    Write-Error "Loi bien dich Peer Agent!"
    exit 1
}
Write-Host "[OK] Bien dich Peer Agent thanh cong!" -ForegroundColor Green

$cp = "target\classes;target\dependency\*"

# 3. Khoi chay Peer Agent
Set-Location $agentDir
if ($Mode -eq "A") {
    Write-Host "[+] Khoi chay Peer Agent A (User 1: minh_khoa - Ports 9001/9101/9201/9301)..." -ForegroundColor Cyan
    & java -cp $cp com.matching.agent.PeerAgentMain agent-a.properties 1 minh_khoa
} elseif ($Mode -eq "B") {
    Write-Host "[+] Khoi chay Peer Agent B (User 2: lan_anh - Ports 9002/9102/9202/9302)..." -ForegroundColor Cyan
    & java -cp $cp com.matching.agent.PeerAgentMain agent-b.properties 2 lan_anh
} else {
    Write-Host "[+] Khoi chay DUAL MODE (Agent A cho Laptop + Agent B cho Dien thoai)..." -ForegroundColor Cyan
    & java -cp $cp com.matching.agent.PeerAgentMain --dual
}
