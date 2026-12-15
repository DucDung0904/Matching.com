# PowerShell Script: Tat toan bo tien trinh cua du an Matching Date P2P Hybrid
# Cach chay: powershell -ExecutionPolicy Bypass -File .\scripts\stop-all.ps1

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " TAT TOAN BO DU AN MATCHING DATE P2P HYBRID" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

$ports = @(8080, 5173, 8888, 8889, 9001, 9002, 9101, 9102, 9201, 9202, 9301, 9302, 3306)
$pidsToStop = @()

foreach ($p in $ports) {
    $tcpConns = Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue
    foreach ($c in $tcpConns) {
        if ($c.OwningProcess -gt 0) { $pidsToStop += $c.OwningProcess }
    }
    $udpEps = Get-NetUDPEndpoint -LocalPort $p -ErrorAction SilentlyContinue
    foreach ($u in $udpEps) {
        if ($u.OwningProcess -gt 0) { $pidsToStop += $u.OwningProcess }
    }
}

$pidsToStop = $pidsToStop | Sort-Object -Unique
if ($pidsToStop.Count -eq 0) {
    Write-Host "[OK] Khong con tien trinh nao cua du an dang chay." -ForegroundColor Green
} else {
    foreach ($procId in $pidsToStop) {
        $proc = Get-Process -Id $procId -ErrorAction SilentlyContinue
        if ($proc) {
            Write-Host "[-] Dang dung PID=$($proc.Id) ($($proc.ProcessName))..." -ForegroundColor Yellow
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
    }
    Start-Sleep -Seconds 1
    Write-Host "[OK] Da tat toan bo tien trinh va giai phong cac cong cua du an!" -ForegroundColor Green
}
