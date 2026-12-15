# PowerShell Script: Kiem thu Ha tang Mang LAN (Ping, Port Scan TCP/UDP, Netstat, Nmap)
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\verify-lan.ps1

param(
    [string]$TargetIp = "",
    [string]$PhoneIp = ""
)

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " KIEM THU HA TANG LAN (GD0 - PING, PORT SCAN, NETSTAT)" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

$netConfig = Get-NetIPConfiguration | Where-Object {
    $_.IPv4DefaultGateway -ne $null -and
    $_.NetAdapter.Status -eq "Up" -and
    $_.InterfaceAlias -notmatch "WSL|vEthernet|VirtualBox|VMware|Loopback"
} | Select-Object -First 1

$laptopIp = if ($TargetIp) { $TargetIp } elseif ($netConfig) { $netConfig.IPv4Address.IPAddress } else { "127.0.0.1" }
$gatewayIp = if ($PhoneIp) { $PhoneIp } elseif ($netConfig) { $netConfig.IPv4DefaultGateway.NextHop } else { "" }

Write-Host "[1] Kiem tra ICMP Ping toi IP Laptop ($laptopIp) va Gateway/Hotspot ($gatewayIp):" -ForegroundColor Yellow
ping -n 2 $laptopIp
if ($gatewayIp) {
    Write-Host "`n--- Ping toi Gateway / Dien thoai phat Hotspot ($gatewayIp) ---" -ForegroundColor Gray
    ping -n 2 $gatewayIp
}

Write-Host "`n[2] Kiem tra bang Socket dang lang nghe tren 0.0.0.0 (netstat -ano):" -ForegroundColor Yellow
netstat -ano | Select-String ":8080|:8888|:9001|:9101|:9201|:9301|:3306"

Write-Host "`n[3] Quet cac cong TCP tren IP LAN ($laptopIp) (Tuong duong nmap -sT -p 8080,9101,9301 $laptopIp):" -ForegroundColor Yellow
$tcpPorts = @(8080, 9101, 9301)
foreach ($p in $tcpPorts) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect($laptopIp, $p, $null, $null)
        $wait = $async.AsyncWaitHandle.WaitOne(1500, $false)
        if ($wait -and $client.Connected) {
            Write-Host "  [OPEN] TCP ${laptopIp}:${p} - Ket noi 3-way handshake thanh cong!" -ForegroundColor Green
        }
        else {
            Write-Host "  [CLOSED/FILTERED] TCP ${laptopIp}:${p} (Hay chac chan da chay LanNetworkProbe.java)" -ForegroundColor Red
        }
    }
    catch {
        Write-Host "  [CLOSED] TCP ${laptopIp}:${p} - $($_.Exception.Message)" -ForegroundColor Red
    }
    finally {
        $client.Close()
    }
}

Write-Host "`n[4] Kiem tra gui goi UDP Broadcast Discovery toi cong 8888:" -ForegroundColor Yellow
$udpClient = New-Object System.Net.Sockets.UdpClient
try {
    $udpClient.EnableBroadcast = $true
    $udpClient.Client.ReceiveTimeout = 2000
    $bytes = [System.Text.Encoding]::UTF8.GetBytes("DISCOVER_MATCHING_SERVER|POWERSHELL_VERIFY")
    $ep = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Broadcast, 8888)
    [void]$udpClient.Send($bytes, $bytes.Length, $ep)

    $remoteEp = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)
    $recvBytes = $udpClient.Receive([ref]$remoteEp)
    $reply = [System.Text.Encoding]::UTF8.GetString($recvBytes)
    Write-Host "  [OPEN/OK] Nhan phan hoi UDP tu $($remoteEp.Address):$($remoteEp.Port) -> $reply" -ForegroundColor Green
}
catch {
    Write-Host "  [TIMEOUT] Khong nhan duoc phan hoi UDP 8888 (Hay chay LanNetworkProbe.java hoac mo Firewall)" -ForegroundColor Red
}
finally {
    $udpClient.Close()
}

if (Get-Command nmap -ErrorAction SilentlyContinue) {
    Write-Host "`n[5] Chay Nmap thuc te tren $laptopIp :" -ForegroundColor Yellow
    nmap -sT -p 8080, 9101, 9301 $laptopIp
}
else {
    Write-Host "`n[Goi y] Neu muon cai Nmap tren Windows de chup anh bao cao, chay lenh:" -ForegroundColor Cyan
    Write-Host "        winget install Insecure.Nmap" -ForegroundColor White
}
