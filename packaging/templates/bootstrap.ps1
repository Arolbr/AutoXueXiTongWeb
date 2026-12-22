<#
  SuperStar Web 一键启动
  - 检测环境（Java / MySQL / Python / 依赖 / 浏览器）
  - 缺失时尝试 winget 自动安装
  - 选可用端口、初始化数据库、打印本机与局域网访问地址
  - 用法：powershell -ExecutionPolicy Bypass -File bootstrap.ps1 [-CheckOnly]
#>
param([switch]$CheckOnly)

$ErrorActionPreference = "Continue"
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

# ---------- Kanade 启动图标 ----------
function Show-Logo {
    $c = "Cyan"
    Write-Host ""
    Write-Host "  ██╗  ██╗ █████╗ ███╗   ██╗ █████╗ ██████╗ ███████╗" -ForegroundColor $c
    Write-Host "  ██║ ██╔╝██╔══██╗████╗  ██║██╔══██╗██╔══██╗██╔════╝" -ForegroundColor $c
    Write-Host "  █████╔╝ ███████║██╔██╗ ██║███████║██║  ██║█████╗  " -ForegroundColor $c
    Write-Host "  ██╔═██╗ ██╔══██║██║╚██╗██║██╔══██║██║  ██║██╔══╝  " -ForegroundColor $c
    Write-Host "  ██║  ██╗██║  ██║██║ ╚████║██║  ██║██████╔╝███████╗" -ForegroundColor $c
    Write-Host "  ╚═╝  ╚═╝╚═╝  ╚═╝╚═╝  ╚═══╝╚═╝  ╚═╝╚═════╝ ╚══════╝" -ForegroundColor $c
    Write-Host "        SuperStar Web  ·  Kanade-2.11 version" -ForegroundColor DarkGray
    Write-Host ""
}

function Info($m) { Write-Host "[信息] $m" -ForegroundColor Cyan }
function Ok($m)   { Write-Host "[通过] $m" -ForegroundColor Green }
function Warn($m) { Write-Host "[注意] $m" -ForegroundColor Yellow }
function Bad($m)  { Write-Host "[缺失] $m" -ForegroundColor Red }

function Have($cmd) { return [bool](Get-Command $cmd -ErrorAction SilentlyContinue) }

function Winget-Install($id, $name) {
    if (-not (Have winget)) { Bad "$name 缺失，且本机没有 winget，请手动安装"; return $false }
    Info "正在用 winget 安装 $name（$id）..."
    & winget install --id $id -e --silent --accept-package-agreements --accept-source-agreements 2>&1 | Out-Null
    $env:Path = [System.Environment]::GetEnvironmentVariable("Path","Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path","User")
    return $true
}

# ---------- 1. Java ----------
$java = $null
foreach ($cand in @("java", "$Root\runtime\jdk\bin\java.exe")) {
    if (Have $cand) { $java = $cand; break }
}
if ($java) {
    $ver = (& $java -version 2>&1 | Select-Object -First 1) -join ""
    Ok "Java: $ver"
} else {
    Bad "未找到 Java"
    if (-not $CheckOnly) { Winget-Install "EclipseAdoptium.Temurin.21.JDK" "Java 21" | Out-Null; $java = "java" }
}

# ---------- 2. Python（挑一个依赖齐全的解释器） ----------
$imports = "import requests, lxml, rich, websocket, PIL, numpy, cryptography, ddddocr"
$cands = @(
    "R:\python\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python313\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe",
    "python", "python3"
)
$py = $null
$fallback = $null
foreach ($cand in $cands) {
    if (-not (Have $cand)) { continue }
    if (-not $fallback) { $fallback = $cand }
    & $cand -c $imports 2>$null
    if ($LASTEXITCODE -eq 0) { $py = $cand; break }
}
if (-not $py) { $py = $fallback }
if ($py) {
    $pv = (& $py --version 2>&1) -join ""
    Ok "Python: $pv ($py)"
} else {
    Bad "未找到 Python"
    if (-not $CheckOnly) { Winget-Install "Python.Python.3.13" "Python 3.13" | Out-Null; $py = "python" }
}

# ---------- 3. Python 依赖（按 requirements.txt 安装） ----------
if ($py -and -not $CheckOnly) {
    & $py -c $imports 2>$null
    if ($LASTEXITCODE -ne 0) {
        $req = Join-Path $Root "python-core\requirements.txt"
        Info "安装缺失的 Python 依赖（首次约 1~3 分钟）..."
        & $py -m pip install --quiet --upgrade pip 2>&1 | Out-Null
        if (Test-Path $req) {
            & $py -m pip install --quiet -r $req 2>&1 | Out-Null
        } else {
            & $py -m pip install --quiet requests lxml rich websocket-client pillow numpy cryptography ddddocr rapidocr-onnxruntime 2>&1 | Out-Null
        }
        & $py -c $imports 2>$null
    }
    if ($LASTEXITCODE -eq 0) { Ok "Python 依赖齐全" }
    else {
        Warn "依赖仍不完整，逐个补装..."
        & $py -m pip install --quiet requests lxml rich websocket-client pillow numpy cryptography 2>&1 | Out-Null
        & $py -c "import requests, lxml, rich, websocket, PIL, numpy, cryptography" 2>$null
        if ($LASTEXITCODE -eq 0) { Ok "核心依赖已补齐（OCR 可选）" } else { Warn "Python 依赖安装失败，请手动执行 pip install -r python-core\requirements.txt" }
    }
}
# ---------- 4. MySQL ----------
$mysql = $null
foreach ($cand in @("mysql", "C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")) {
    if (Have $cand) { $mysql = $cand; break }
}
$mysqlSvc = Get-Service -Name "MySQL80","MySQL","MariaDB" -ErrorAction SilentlyContinue |
            Where-Object { $_.Status -eq "Running" } | Select-Object -First 1
if ($mysql -and $mysqlSvc) {
    Ok "MySQL: 服务 $($mysqlSvc.Name) 运行中"
} elseif ($mysqlSvc) {
    Warn "MySQL 服务在运行，但命令行 mysql 不在 PATH（建库步骤会跳过）"
} else {
    Bad "MySQL 未运行"
    if (-not $CheckOnly) {
        if (Winget-Install "Oracle.MySQL" "MySQL 8") { 
            Warn "MySQL 已安装，请设置 root 密码后运行 init-mysql.bat 建库"
        }
    }
}

# ---------- 5. 浏览器（视频真播需要） ----------
$chrome = @(
    "C:\Program Files\Google\Chrome\Application\chrome.exe",
    "C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "C:\Program Files\Microsoft\Edge\Application\msedge.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1
if ($chrome) { Ok "浏览器: $chrome" } else { Warn "未找到 Chrome/Edge，视频真播模式不可用（接口模式仍可）" }

# ---------- 6. Redis（可选） ----------
if (Have redis-server) { Ok "Redis: 已安装" } else { Warn "Redis: 未安装（可选，进度缓存会退化为内存）" }

if ($CheckOnly) { Info "仅检测完成"; exit 0 }

# ---------- 7. 选可用端口 ----------
function Test-Port($p) {
    $inUse = $false
    try {
        $conn = Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction Stop
        if ($conn) { $inUse = $true }
    } catch { }
    return $inUse
}
$port = 7080
while ($port -lt 7900 -and (Test-Port $port)) { $port++ }

# ---------- 8. 建库（若还没建） ----------
if ($mysql -and $mysqlSvc) {
    # 优先用环境变量里的 root 密码；没有就静默试一次免密，再不行才询问
    if (-not $env:MYSQL_PWD) {
        $probe = (& $mysql -u root -N -e "SELECT 1;" 2>$null) -join ""
        if ($probe.Trim() -ne "1") {
            Warn "需要 MySQL root 密码来检查/创建数据库（只需输入一次，之后可用环境变量 MYSQL_PWD）"
            $sec = Read-Host -AsSecureString "请输入 MySQL root 密码（直接回车跳过建库）"
            $env:MYSQL_PWD = [Runtime.InteropServices.Marshal]::PtrToStringAuto(
                [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
        }
    }

    $exists = (& $mysql -u root -N -e "SHOW DATABASES LIKE 'superstar';" 2>$null) -join ""
    if ($exists.Trim() -eq "superstar") {
        Ok "数据库 superstar 已存在"
    } else {
        Warn "数据库 superstar 不存在，尝试按 schema-mysql.sql 创建..."
        $schema = Join-Path $Root "schema-mysql.sql"
        if (Test-Path $schema) {
            Get-Content $schema -Raw | & $mysql -u root --default-character-set=utf8mb4 2>$null
            $again = (& $mysql -u root -N -e "SHOW DATABASES LIKE 'superstar';" 2>$null) -join ""
            if ($again.Trim() -eq "superstar") { Ok "数据库已创建" }
            else { Warn "建库失败：请手动执行 schema-mysql.sql（或设置 MYSQL_PWD 后重试）" }
        }
    }
}
Show-Logo

# ---------- 9. 启动 ----------
$env:SUPERSTAR_HOME   = Join-Path $Root "python-core"
$env:SUPERSTAR_BRIDGE = Join-Path $Root "python-bridge\bridge.py"
if ($py) { $env:SUPERSTAR_PYTHON = $py }
if (-not $env:DB_USER)     { $env:DB_USER = "superstar" }
if (-not $env:DB_PASSWORD) { $env:DB_PASSWORD = "superstar" }

$ips = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
       Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" } |
       Select-Object -ExpandProperty IPAddress

Write-Host ""
Write-Host "================ SuperStar Web ================" -ForegroundColor Magenta
Write-Host ("  前端地址:   http://127.0.0.1:{0}/" -f $port) -ForegroundColor White
Write-Host ("  后端接口:   http://127.0.0.1:{0}/api" -f $port) -ForegroundColor White
Write-Host ("  服务端口:   {0}" -f $port) -ForegroundColor White
foreach ($ip in $ips) {
    Write-Host ("  局域网访问: http://{0}:{1}/" -f $ip, $port) -ForegroundColor Green
}
Write-Host "===============================================" -ForegroundColor Magenta
Write-Host ""

# ---------- 10. ngrok 公网穿透（检测到才启用） ----------
function Find-Ngrok {
    $cmd = Get-Command ngrok -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($p in @(
        "R:\RustTools\ngrok\ngrok.exe",
        "R:\ngrok\ngrok.exe",
        "$env:LOCALAPPDATA\Microsoft\WindowsApps\ngrok.exe",
        "$env:LOCALAPPDATA\ngrok\ngrok.exe",
        "$Root\tools\ngrok.exe"
    )) { if (Test-Path $p) { return $p } }
    if ($env:NGROK) { return $env:NGROK }
    return $null
}

$ngrokProc = $null
$ngrok = Find-Ngrok
if (-not $ngrok) {
    Write-Host "[跳过] 未检测到 ngrok，公网穿透不启用（仅本机/局域网访问）" -ForegroundColor DarkGray
} else {
    try {
        $ver = (& $ngrok version 2>&1 | Select-Object -First 1) -join ""
        Ok "ngrok: $ver"
    } catch { }

    # 若已有隧道在 4040 暴露同一端口，直接复用
    $reuse = $null
    try {
        $t = Invoke-RestMethod "http://127.0.0.1:4040/api/tunnels" -TimeoutSec 2
        $reuse = $t.tunnels | Where-Object { $_.config.addr -eq "http://127.0.0.1:$port" -or $_.config.addr -eq "localhost:$port" } | Select-Object -First 1
    } catch { }

    if ($reuse) {
        Ok "ngrok 隧道已存在：$($reuse.public_url)"
    } else {
        Info "启动 ngrok，将本地端口 $port 暴露到公网..."
        try {
            $ngrokProc = Start-Process -FilePath $ngrok -ArgumentList "http", "$port", "--log", "stdout", "--log-level", "warn" -WindowStyle Hidden -PassThru
        } catch {
            Warn "ngrok 启动失败：$($_.Exception.Message)"
        }
    }

    # 轮询 ngrok API 拿到公网地址（最多等 15 秒）
    $publicUrl = $null
    for ($i = 0; $i -lt 15; $i++) {
        Start-Sleep -Seconds 1
        try {
            $t = Invoke-RestMethod "http://127.0.0.1:4040/api/tunnels" -TimeoutSec 2
            $u = $t.tunnels | Where-Object { $_.public_url -like "https://*" } | Select-Object -First 1
            if ($u) { $publicUrl = $u.public_url; break }
        } catch { }
    }

    if ($publicUrl) {
        Write-Host ("  公网访问:   {0}/" -f $publicUrl) -ForegroundColor Yellow
        Write-Host "  （首次打开若出现 ngrok 提示页，点 Visit Site 即可）" -ForegroundColor DarkGray
    } else {
        Warn "ngrok 未在 15 秒内给出公网地址（可能未登录：ngrok config add-authtoken <TOKEN>）"
        if ($ngrokProc -and $ngrokProc.HasExited) {
            Warn ("ngrok 进程已退出，退出码 {0}" -f $ngrokProc.ExitCode)
        }
    }
}

Set-Location $Root
try {
    & $java "-Xmx1g" "-Dfile.encoding=UTF-8" -jar "superstar-web-0.1.0.jar" "--server.port=$port"
} finally {
    if ($ngrokProc -and -not $ngrokProc.HasExited) {
        try { Stop-Process -Id $ngrokProc.Id -Force -ErrorAction SilentlyContinue } catch { }
    }
}
