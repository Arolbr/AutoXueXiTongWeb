import pathlib, io

D = pathlib.Path(r"R:\SuperStarWebService\dist\SuperStarWeb")
enc = lambda s: s.replace("\r\n", "\n").replace("\n", "\r\n")

# ---------------- bootstrap.ps1 ----------------
ps = r'''
<#
  SuperStar Web 一键启动
  - 检测环境（Java / MySQL / Python / 依赖 / 浏览器）
  - 缺失时尝试 winget 自动安装
  - 选可用端口、初始化数据库、打印本机与局域网访问地址
  - 用法：powershell -ExecutionPolicy Bypass -File bootstrap.ps1 [-CheckOnly]
#>
param([switch]$CheckOnly)

$ErrorActionPreference = "Continue"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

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

# ---------- 2. Python ----------
$py = $null
foreach ($cand in @("python", "python3", "R:\python\python.exe", "$env:LOCALAPPDATA\Programs\Python\Python313\python.exe")) {
    if (Have $cand) { $py = $cand; break }
}
if ($py) {
    $pv = (& $py --version 2>&1) -join ""
    Ok "Python: $pv"
} else {
    Bad "未找到 Python"
    if (-not $CheckOnly) { Winget-Install "Python.Python.3.13" "Python 3.13" | Out-Null; $py = "python" }
}

# ---------- 3. Python 依赖 ----------
if ($py -and -not $CheckOnly) {
    $need = @()
    & $py -c "import requests, lxml, rich, websocket, PIL, numpy, ddddocr" 2>$null
    if ($LASTEXITCODE -ne 0) {
        Info "安装 Python 依赖（requests lxml rich websocket-client pillow numpy ddddocr）..."
        & $py -m pip install --quiet --upgrade pip 2>&1 | Out-Null
        & $py -m pip install --quiet requests lxml rich websocket-client pillow numpy ddddocr 2>&1 | Out-Null
    }
    & $py -c "import requests, lxml, rich, websocket, PIL, numpy, ddddocr" 2>$null
    if ($LASTEXITCODE -eq 0) { Ok "Python 依赖齐全" } else { Warn "部分 Python 依赖安装失败（验证码/人脸相关功能会受影响）" }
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
    $env:MYSQL_PWD = $env:MYSQL_PWD
    $exists = & $mysql -u root -N -e "SHOW DATABASES LIKE 'superstar';" 2>$null
    if (-not $exists) {
        Warn "数据库 superstar 不存在，尝试用 schema-mysql.sql 创建（需要 root 密码）..."
        & $mysql -u root -p < schema-mysql.sql
    }
}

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

Set-Location $Root
& $java -Xmx1g -Dfile.encoding=UTF-8 -jar "superstar-web-0.1.0.jar" --server.port=$port
'''

# ---------------- 启动服务.bat：CRLF + 无 BOM ----------------
bat = '''@echo off
chcp 65001 >nul
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0bootstrap.ps1"
if errorlevel 1 pause
pause
'''

(D / "bootstrap.ps1").write_bytes(enc(ps.lstrip("\n")).encode("utf-8"))
(D / "启动服务.bat").write_bytes(enc(bat).encode("utf-8"))

print("bootstrap.ps1 / 启动服务.bat 已写入")
print("bat 头 8 字节:", [f"{b:02X}" for b in (D / "启动服务.bat").read_bytes()[:8]])
