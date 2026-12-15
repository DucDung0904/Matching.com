# PowerShell Script: Tu dong phat hien IP LAN (Wi-Fi / Hotspot) va sinh cau hinh khong dung localhost
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\detect-lan-env.ps1

param(
    [string]$ManualIp = ""
)

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " QUET HA TANG MANG LAN & SINH CAU HINH TU DONG (GD0)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

$lanIp = $ManualIp
$gatewayIp = "N/A"
$prefixLength = 24
$adapterName = "Manual"

if ([string]::IsNullOrWhiteSpace($lanIp)) {
    # Uu tien card Wi-Fi dang ket noi co Default Gateway (bo qua WSL, Hyper-V, VirtualBox, Loopback)
    $netConfig = Get-NetIPConfiguration | Where-Object {
        $_.IPv4DefaultGateway -ne $null -and
        $_.NetAdapter.Status -eq "Up" -and
        $_.InterfaceAlias -notmatch "WSL|vEthernet|VirtualBox|VMware|Loopback"
    } | Select-Object -First 1

    if ($null -eq $netConfig) {
        $ipObj = Get-NetIPAddress -AddressFamily IPv4 | Where-Object {
            $_.IPAddress -ne "127.0.0.1" -and
            $_.IPAddress -notlike "169.254.*" -and
            $_.InterfaceAlias -notmatch "WSL|vEthernet|Loopback"
        } | Select-Object -First 1

        if ($null -ne $ipObj) {
            $lanIp = $ipObj.IPAddress
            $prefixLength = $ipObj.PrefixLength
            $adapterName = $ipObj.InterfaceAlias
        }
    }
    else {
        $lanIp = $netConfig.IPv4Address.IPAddress
        $prefixLength = $netConfig.IPv4Address.PrefixLength
        $gatewayIp = $netConfig.IPv4DefaultGateway.NextHop
        $adapterName = $netConfig.InterfaceAlias
    }
}

if ([string]::IsNullOrWhiteSpace($lanIp)) {
    Write-Error "Khong tim thay IP LAN! Hay ket noi Wi-Fi hoac Hotspot dien thoai roi chay lai."
    exit 1
}

# Tinh dia chi Directed Broadcast cua Subnet (VD: 192.168.43.100/24 -> 192.168.43.255)
$ipBytes = ([System.Net.IPAddress]::Parse($lanIp)).GetAddressBytes()
[Array]::Reverse($ipBytes)
$ipInt = [System.BitConverter]::ToUInt32($ipBytes, 0)
$maskInt = if ($prefixLength -eq 0) { 0 } else { [uint32]::MaxValue -shl (32 - $prefixLength) }
$broadcastInt = $ipInt -bor (-bnot $maskInt)
$bBytes = [System.BitConverter]::GetBytes([uint32]$broadcastInt)
[Array]::Reverse($bBytes)
$broadcastIp = ([System.Net.IPAddress]::new($bBytes)).ToString()

Write-Host " [+] Card mang dang dung : $adapterName" -ForegroundColor Green
Write-Host " [+] IP LAN cua Laptop   : $lanIp / $prefixLength" -ForegroundColor Green
Write-Host " [+] Default Gateway     : $gatewayIp (Neu phat Hotspot tu DT, day thuong la IP cua Dien thoai)" -ForegroundColor Yellow
Write-Host " [+] Subnet Broadcast IP : $broadcastIp" -ForegroundColor Green

$projectRoot = Split-Path -Parent $PSScriptRoot

# 1. Tao cau hinh React (.env.development) - Khong hardcode localhost cho Server
$frontendDir = Join-Path $projectRoot "matching-frontend"
New-Item -ItemType Directory -Force -Path $frontendDir | Out-Null
$envFile = Join-Path $frontendDir ".env.development"

$envContent = @"
# Tu dong sinh boi scripts/detect-lan-env.ps1
# TUYET DOI KHONG DUNG localhost DE DIEN THOAI TRONG LAN GOI DUOC SERVER
VITE_LAN_SERVER_IP=$lanIp
VITE_API_BASE_URL=http://${lanIp}:8080/api
VITE_SERVER_WS_URL=ws://${lanIp}:8080/ws-matching

# Cau noi React <-> Peer Agent:
# - Tren Laptop (User A): dung ws://127.0.0.1:9001
# - Tren Dien thoai (User B):
#   + Neu chay Termux tren DT Android: ws://127.0.0.1:9001
#   + Neu dung Agent B chay ho tren Laptop: ws://${lanIp}:9002
VITE_DEFAULT_AGENT_A_WS=ws://127.0.0.1:9001
VITE_DEFAULT_AGENT_B_WS=ws://${lanIp}:9002
"@
Set-Content -Path $envFile -Value $envContent -Encoding UTF8
Write-Host " [OK] Da sinh file: matching-frontend\.env.development" -ForegroundColor Cyan

# 2. Tao cau hinh Peer Agent A & B
$agentDir = Join-Path $projectRoot "peer-agent"
New-Item -ItemType Directory -Force -Path $agentDir | Out-Null

$agentAContent = @"
# Cau hinh mang cho Peer Agent A (Chay tren Laptop - User A)
agent.name=PeerAgent-Laptop-UserA
agent.bind.ip=0.0.0.0
agent.advertise.ip=$lanIp
agent.ws.bridge.port=9001
agent.tcp.chat.port=9101
agent.udp.peer.port=9201
agent.tcp.file.port=9301
network.udp.discovery.port=8888
network.udp.broadcast.ip=$broadcastIp
server.fallback.url=http://${lanIp}:8080
"@
Set-Content -Path (Join-Path $agentDir "agent-a.properties") -Value $agentAContent -Encoding UTF8

$phoneIpHint = if ($gatewayIp -ne "N/A") { $gatewayIp } else { $lanIp }
$agentBContent = @"
# Cau hinh mang cho Peer Agent B (Danh cho Dien thoai User B)
# - Neu chay tren Android Termux: doi agent.advertise.ip thanh IP cua Dien thoai ($phoneIpHint)
# - Neu chay Instance thu 2 tren Laptop de Dien thoai dieu khien qua Wi-Fi: giu nguyen $lanIp va bo port 9002/9102/9202/9302
agent.name=PeerAgent-Phone-UserB
agent.bind.ip=0.0.0.0
agent.advertise.ip=$lanIp
agent.ws.bridge.port=9002
agent.tcp.chat.port=9102
agent.udp.peer.port=9202
agent.tcp.file.port=9302
network.udp.discovery.port=8888
network.udp.broadcast.ip=$broadcastIp
server.fallback.url=http://${lanIp}:8080
"@
Set-Content -Path (Join-Path $agentDir "agent-b.properties") -Value $agentBContent -Encoding UTF8
Write-Host " [OK] Da sinh file: peer-agent\agent-a.properties va agent-b.properties" -ForegroundColor Cyan

Write-Host ""
Write-Host ">>> Tom tat URL truy cap tu Dien thoai:" -ForegroundColor Magenta
Write-Host "    - Kiem tra Probe GD0 : http://${lanIp}:8080" -ForegroundColor White
Write-Host "    - Giao dien React    : http://${lanIp}:5173" -ForegroundColor White
