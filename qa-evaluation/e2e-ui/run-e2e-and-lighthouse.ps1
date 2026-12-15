$ErrorActionPreference = 'Stop'

$RootDir = 'd:\N3 HK1\Matching.com'
$QaE2eDir = "$RootDir\qa-evaluation\e2e-ui"
$LogDir = "$RootDir\qa-evaluation\logs"
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$MysqlExe = 'C:\xampp\mysql\bin\mysql.exe'
$QaSchema = 'matching_p2p_qa_test'

if ($QaSchema -ne 'matching_p2p_qa_test') {
    throw 'Safety guard: must ONLY target matching_p2p_qa_test!'
}

Write-Host "[1/5] Don sach 13 bang chi rieng trong $QaSchema (khong cham matching_p2p_db)..."
$TruncateSql = @"
SET FOREIGN_KEY_CHECKS=0;
TRUNCATE TABLE connect_sessions;
TRUNCATE TABLE daily_picks;
TRUNCATE TABLE impressions;
TRUNCATE TABLE matches;
TRUNCATE TABLE swipes;
TRUNCATE TABLE user_blocks;
TRUNCATE TABLE user_stats;
TRUNCATE TABLE questionnaire_answers;
TRUNCATE TABLE profile_interests;
TRUNCATE TABLE preferences;
TRUNCATE TABLE profiles;
TRUNCATE TABLE interests;
TRUNCATE TABLE users;
ALTER TABLE users AUTO_INCREMENT = 100;
SET FOREIGN_KEY_CHECKS=1;
"@
$TruncateSql | & $MysqlExe -u root $QaSchema
if ($LASTEXITCODE -ne 0) { throw "MySQL truncate failed on $QaSchema" }

# Tao Java @argfile tu server-cp.txt voi dau '/' de tranh vuot gioi han command line Windows
$CpRaw = (Get-Content -Raw "$QaE2eDir\server-cp.txt").Trim().Replace('\', '/')
$FullCp = "target/classes;target/test-classes;$CpRaw"
$ArgFilePath = "$QaE2eDir\server-java.args"
@(
    '-cp'
    "`"$FullCp`""
) | Set-Content -Path $ArgFilePath -Encoding Ascii

$Procs = @()
try {
    Write-Host '[2/5] Khoi dong Isolated Test Server (port 18080, UDP 18888/18889, profile=test)...'
    $ServerProc = Start-Process -FilePath 'java' `
        -ArgumentList @('@..\qa-evaluation\e2e-ui\server-java.args', 'com.matching.server.MatchingServerApplication', '--spring.profiles.active=test', '--server.port=18080', '--app.network.peer-timeout-seconds=15') `
        -WorkingDirectory "$RootDir\matching-server" `
        -RedirectStandardOutput "$LogDir\e2e_server_out.log" `
        -RedirectStandardError "$LogDir\e2e_server_err.log" `
        -NoNewWindow -PassThru
    $Procs += $ServerProc

    Write-Host '[3/5] Khoi dong Isolated Peer Agent A (19001) & Peer Agent B (19002)...'
    $AgentAProc = Start-Process -FilePath 'java' `
        -ArgumentList @('-cp', 'target\classes', 'com.matching.agent.PeerAgentMain', '..\qa-evaluation\e2e-ui\qa-agent-a.properties', '1', 'qa_agent_a') `
        -WorkingDirectory "$RootDir\peer-agent" `
        -RedirectStandardOutput "$LogDir\e2e_agent_a_out.log" `
        -RedirectStandardError "$LogDir\e2e_agent_a_err.log" `
        -NoNewWindow -PassThru
    $Procs += $AgentAProc

    $AgentBProc = Start-Process -FilePath 'java' `
        -ArgumentList @('-cp', 'target\classes', 'com.matching.agent.PeerAgentMain', '..\qa-evaluation\e2e-ui\qa-agent-b.properties', '2', 'qa_agent_b') `
        -WorkingDirectory "$RootDir\peer-agent" `
        -RedirectStandardOutput "$LogDir\e2e_agent_b_out.log" `
        -RedirectStandardError "$LogDir\e2e_agent_b_err.log" `
        -NoNewWindow -PassThru
    $Procs += $AgentBProc

    Write-Host '[4/5] Khoi dong Isolated Vite Frontend (port 15173, --mode qa)...'
    $env:VITE_LAN_SERVER_IP = '127.0.0.1'
    $env:VITE_API_BASE_URL = 'http://127.0.0.1:18080/api'
    $env:VITE_SERVER_WS_URL = 'ws://127.0.0.1:18080/ws-matching'
    $env:VITE_DEFAULT_AGENT_A_WS = 'ws://127.0.0.1:19001'
    $env:VITE_DEFAULT_AGENT_B_WS = 'ws://127.0.0.1:19002'

    $ViteProc = Start-Process -FilePath 'node' `
        -ArgumentList @('node_modules\vite\bin\vite.js', '--host', '127.0.0.1', '--port', '15173', '--mode', 'qa') `
        -WorkingDirectory "$RootDir\matching-frontend" `
        -RedirectStandardOutput "$LogDir\e2e_vite_out.log" `
        -RedirectStandardError "$LogDir\e2e_vite_err.log" `
        -NoNewWindow -PassThru
    $Procs += $ViteProc

    # Cho Test Server (18080), Peer Agents (19001/19002) & Vite (15173) san sang
    $ReadyServer = $false
    for ($i = 0; $i -lt 45; $i++) {
        if ($ServerProc.HasExited) { break }
        try {
            $r = Invoke-WebRequest -Uri 'http://127.0.0.1:18080/api/network/info' -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { $ReadyServer = $true; break }
        } catch {}
        Start-Sleep -Seconds 1
    }
    if (-not $ReadyServer) { throw 'Test Server 18080 khong san sang sau 45s!' }

    $ReadyVite = $false
    for ($i = 0; $i -lt 25; $i++) {
        try {
            $r = Invoke-WebRequest -Uri 'http://127.0.0.1:15173/login' -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { $ReadyVite = $true; break }
        } catch {}
        Start-Sleep -Seconds 1
    }
    if (-not $ReadyVite) { throw 'Test Vite 15173 khong san sang sau 25s!' }

    Start-Sleep -Seconds 2
    if ($AgentAProc.HasExited -or $AgentBProc.HasExited) {
        throw 'Test Peer Agent A hoac B da thoat som! Kiem tra e2e_agent_*.log'
    }

    Write-Host '[5/5] Chay Playwright E2E + Axe Accessibility + Lighthouse Audit...'
    Push-Location $QaE2eDir
    $PlaywrightExit = 0
    $LighthouseExit = 0
    try {
        & npx.cmd playwright test 2>&1 | Tee-Object -FilePath "$LogDir\e2e_playwright.log"
        $PlaywrightExit = $LASTEXITCODE
        & node run-lighthouse.mjs 2>&1 | Tee-Object -FilePath "$LogDir\e2e_lighthouse.log"
        $LighthouseExit = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    Write-Output "PLAYWRIGHT_EXIT=$PlaywrightExit"
    Write-Output "LIGHTHOUSE_EXIT=$LighthouseExit"
}
finally {
    Write-Host 'Dung cac tien trinh Test Server / Peer Agent / Vite co lap...'
    foreach ($p in $Procs) {
        if ($null -ne $p -and -not $p.HasExited) {
            Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
        }
    }
}
