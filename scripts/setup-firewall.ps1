# PowerShell Script: Mo Windows Firewall cho Do an Matching Date P2P Hybrid
# Chay quyen Administrator:
# Start-Process powershell -Verb RunAs -ArgumentList "-ExecutionPolicy Bypass -File `"$PWD\scripts\setup-firewall.ps1`""

$ErrorActionPreference = "Stop"

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " CAU HINH WINDOWS FIREWALL CHO MANG LAN P2P HYBRID (GD0)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    Write-Warning "Script nay can chay voi quyen Administrator de them Rule vao Windows Firewall!"
    Write-Host "Hay chay lenh sau trong PowerShell:" -ForegroundColor Yellow
    Write-Host "Start-Process powershell -Verb RunAs -ArgumentList '-ExecutionPolicy Bypass -File `"$PSCommandPath`"'" -ForegroundColor Green
    exit 1
}

$rules = @(
    @{ Name = "MatchingP2P_Server_HTTP_WS"; Protocol = "TCP"; Ports = "8080"; Desc = "Spring Boot REST API and STOMP WebSocket" },
    @{ Name = "MatchingP2P_Frontend_Vite"; Protocol = "TCP"; Ports = "5173"; Desc = "React Vite Dev Server for LAN" },
    @{ Name = "MatchingP2P_UDP_Discovery"; Protocol = "UDP"; Ports = "8888,8889"; Desc = "UDP Broadcast Discovery and Server Heartbeat" },
    @{ Name = "MatchingP2P_Agent_WS_Bridge"; Protocol = "TCP"; Ports = "9001,9002"; Desc = "WebSocket Bridge React <-> Peer Agent" },
    @{ Name = "MatchingP2P_Agent_TCP_Chat"; Protocol = "TCP"; Ports = "9101,9102"; Desc = "P2P Direct TCP Chat Socket" },
    @{ Name = "MatchingP2P_Agent_UDP_Peer"; Protocol = "UDP"; Ports = "9201,9202"; Desc = "P2P Direct UDP Typing/Presence/Reliable-UDP" },
    @{ Name = "MatchingP2P_Agent_TCP_File"; Protocol = "TCP"; Ports = "9301,9302"; Desc = "P2P Direct TCP File Transfer Socket" }
)

foreach ($r in $rules) {
    Remove-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue

    $portArray = $r.Ports -split ","
    New-NetFirewallRule `
        -DisplayName $r.Name `
        -Description $r.Desc `
        -Direction Inbound `
        -Action Allow `
        -Protocol $r.Protocol `
        -LocalPort $portArray `
        -Profile Any | Out-Null

    Write-Host "[OK] Da mo $($r.Protocol) Port [$($r.Ports)] - $($r.Desc)" -ForegroundColor Green
}

Remove-NetFirewallRule -DisplayName "MatchingP2P_Allow_ICMPv4_Ping" -ErrorAction SilentlyContinue
New-NetFirewallRule `
    -DisplayName "MatchingP2P_Allow_ICMPv4_Ping" `
    -Description "Allow Ping (ICMPv4 Echo Request) between Laptop and Phone" `
    -Direction Inbound `
    -Action Allow `
    -Protocol ICMPv4 `
    -IcmpType 8 `
    -Profile Any | Out-Null

Write-Host "[OK] Da mo ICMPv4 Echo Request (Ping) cho moi Profile (Private/Public)" -ForegroundColor Green
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " HOAN TAT MO FIREWALL!" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan
