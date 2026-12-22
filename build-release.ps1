#requires -Version 5.1
<#
  一键构建并打便携包（Windows PowerShell 5.1 / PowerShell 7 均可）
  功能：
    1) 构建前端（frontend -> backend/src/main/resources/static）
    2) 构建后端（mvn package，前端已内嵌进 jar）
    3) 组装 dist\SuperStarWeb（后端 jar + python-core + python-bridge + 启动脚本）
    4) 生成 dist\SuperStarWeb-portable.zip（本地完整包）
    5) 生成 dist\release\：把完整 zip 切成每个 < 25MB 的分卷，并附带合并解压脚本和 SHA256SUMS
       可直接把 dist\release 目录里的全部文件上传到 GitHub Release。

  用法：
    powershell -ExecutionPolicy Bypass -File build-release.ps1
    或直接双击 build-release.bat
  可选开关：
    -SkipFrontend     跳过 npm 构建，复用现有 frontend/dist
    -SkipBackend      跳过 mvn 构建，复用 backend/target 里最新的 jar
    -ForceNpmInstall  强制重新执行 npm ci
    -PartBytes 24000000   分卷上限（默认 24,000,000 字节，小于 25MB）
#>
[CmdletBinding()]
param(
    [switch]$SkipFrontend,
    [switch]$SkipBackend,
    [switch]$ForceNpmInstall,
    [long]$PartBytes = 24000000
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location -LiteralPath $Root
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$Utf8Bom = New-Object System.Text.UTF8Encoding($true)
$ReleaseLimit = 25000000L

function Write-Step([string]$msg) {
    Write-Host ""
    Write-Host "==== $msg ====" -ForegroundColor Cyan
}

function Invoke-Native([string]$exe, [string]$workdir, [string[]]$arguments) {
    Push-Location -LiteralPath $workdir
    try {
        & $exe @arguments
        if ($LASTEXITCODE -ne 0) { throw "$exe 构建失败（退出码 $LASTEXITCODE）" }
    } finally {
        Pop-Location
    }
}

function Write-TextFile([string]$path, [string]$text, [bool]$bom = $false) {
    $enc = if ($bom) { $Utf8Bom } else { $Utf8NoBom }
    [IO.File]::WriteAllText($path, $text, $enc)
}

function To-Lf([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return }
    $t = [IO.File]::ReadAllText($path)
    $t = $t -replace "`r`n", "`n" -replace "`r", "`n"
    Write-TextFile $path $t $false
}

if ($PartBytes -le 0 -or $PartBytes -ge $ReleaseLimit) {
    throw "-PartBytes 必须大于 0 且小于 25000000（GitHub 单文件限制）"
}

# ---------------------------------------------------------------- 1. 前端 ----
$frontDist = Join-Path $Root 'frontend\dist'
$staticDir = Join-Path $Root 'backend\src\main\resources\static'
if (-not $SkipFrontend) {
    Write-Step '1/6 构建前端 (npm run build)'
    # 优先 npm.cmd：Windows 自带/部分安装包的 npm.ps1 垫片在 PS5.1 下会吞参数
    $npmCmd = Get-Command npm.cmd -ErrorAction SilentlyContinue
    if (-not $npmCmd) { $npmCmd = Get-Command npm -ErrorAction SilentlyContinue }
    if (-not $npmCmd) { throw '找不到 npm，请先安装 Node.js 20+ 并把 npm 加入 PATH' }
    $npmExe = $npmCmd.Source
    Push-Location -LiteralPath (Join-Path $Root 'frontend')
    try {
        if ($ForceNpmInstall -or -not (Test-Path -LiteralPath 'node_modules')) {
            & $npmExe ci
            if ($LASTEXITCODE -ne 0) {
                Write-Warning 'npm ci 失败，回退 npm install'
                & $npmExe install
                if ($LASTEXITCODE -ne 0) { throw 'npm install 失败' }
            }
        }
        & $npmExe run build
        if ($LASTEXITCODE -ne 0) { throw 'npm run build 失败' }
    } finally { Pop-Location }
    if (-not (Test-Path -LiteralPath (Join-Path $frontDist 'index.html'))) {
        throw '前端构建后没有找到 frontend\dist\index.html'
    }
    Write-Step '复制前端构建产物到 backend\src\main\resources\static'
    if (Test-Path -LiteralPath $staticDir) { Remove-Item -LiteralPath $staticDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $staticDir | Out-Null
    Copy-Item -Path (Join-Path $frontDist '*') -Destination $staticDir -Recurse -Force
} elseif (-not (Test-Path -LiteralPath (Join-Path $staticDir 'index.html'))) {
    throw '指定了 -SkipFrontend，但 backend\src\main\resources\static\index.html 不存在'
}

# ---------------------------------------------------------------- 2. 后端 ----
Write-Step '2/6 构建后端 (mvn package)'
if (-not $SkipBackend) {
    $mvn = Get-Command mvn -ErrorAction SilentlyContinue
    if (-not $mvn) { throw '找不到 mvn，请先安装 Maven 3.9+ 并加入 PATH' }
    Invoke-Native 'mvn' (Join-Path $Root 'backend') @('-B', '-DskipTests', 'package')
}
$targetDir = Join-Path $Root 'backend\target'
$jarFile = Get-ChildItem -LiteralPath $targetDir -Filter '*.jar' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch 'original' } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jarFile) { throw 'backend\target 下没有找到可执行 jar' }
$jarName = $jarFile.Name
Write-Host "后端 jar: $($jarFile.FullName) ($([Math]::Round($jarFile.Length / 1MB, 2)) MB)"

# ---------------------------------------------------------------- 3. 组装 ----
Write-Step '3/6 组装便携目录 dist\SuperStarWeb.new'
$distDir = Join-Path $Root 'dist'
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$stageDir = Join-Path $distDir 'SuperStarWeb.new'
if (Test-Path -LiteralPath $stageDir) { Remove-Item -LiteralPath $stageDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stageDir | Out-Null

# 3.1 后端 jar + 启动模板
Copy-Item -LiteralPath $jarFile.FullName -Destination (Join-Path $stageDir $jarName) -Force
$tplDir = Join-Path $Root 'packaging\templates'
foreach ($name in @('bootstrap.ps1', 'start.sh', '说明.txt', '启动服务.bat', 'init-mysql.bat', 'init-mysql.sh')) {
    $src = Join-Path $tplDir $name
    if (-not (Test-Path -LiteralPath $src)) { throw "缺少打包模板: $src" }
    Copy-Item -LiteralPath $src -Destination (Join-Path $stageDir $name) -Force
}
# 模板里的 jar 名跟着实际构建产物走（版本号变化也不用改模板）
foreach ($name in @('bootstrap.ps1', 'start.sh', '说明.txt')) {
    $p = Join-Path $stageDir $name
    $rawBytes = [IO.File]::ReadAllBytes($p)
    $hadBom = ($rawBytes.Length -ge 3 -and $rawBytes[0] -eq 0xEF -and $rawBytes[1] -eq 0xBB -and $rawBytes[2] -eq 0xBF)
    $t = [IO.File]::ReadAllText($p)
    $t = [regex]::Replace($t, 'superstar-web-[0-9A-Za-z._-]+\.jar', $jarName)
    Write-TextFile $p $t $hadBom
}
To-Lf (Join-Path $stageDir 'start.sh')
To-Lf (Join-Path $stageDir 'init-mysql.sh')
Copy-Item -LiteralPath (Join-Path $Root 'backend\src\main\resources\schema-mysql.sql') -Destination (Join-Path $stageDir 'schema-mysql.sql') -Force

# 3.2 python-core（剔除运行期数据/缓存/配置）
Copy-Item -LiteralPath (Join-Path $Root 'python-core') -Destination (Join-Path $stageDir 'python-core') -Recurse -Force
$dstCore = Join-Path $stageDir 'python-core'
$runtimeDataDir = Join-Path $dstCore 'data'
$badDirs = Get-ChildItem -LiteralPath $dstCore -Recurse -Directory -Force |
    Where-Object {
        $_.Name -in @('__pycache__', '.pytest_cache', '.mypy_cache') -or
        ($_.FullName -ieq $runtimeDataDir)
    } | Sort-Object { $_.FullName.Length } -Descending
foreach ($d in $badDirs) {
    if (Test-Path -LiteralPath $d.FullName) { Remove-Item -LiteralPath $d.FullName -Recurse -Force }
}
$badFiles = Get-ChildItem -LiteralPath $dstCore -Recurse -File -Force |
    Where-Object {
        $_.Extension -in @('.pyc', '.pyo', '.log', '.db') -or
        $_.Name -in @('config.ini', 'report.json', 'answers.sqlite3', 'Thumbs.db', '.DS_Store') -or
        $_.Name -match '^cookies.*\.json$' -or $_.Name -match '\.sqlite3?$'
    }
foreach ($f in $badFiles) { Remove-Item -LiteralPath $f.FullName -Force }

# 3.3 python-bridge
Copy-Item -LiteralPath (Join-Path $Root 'python-bridge') -Destination (Join-Path $stageDir 'python-bridge') -Recurse -Force
$dstBridge = Join-Path $stageDir 'python-bridge'
$bridgeJunk = Get-ChildItem -LiteralPath $dstBridge -Recurse -Force |
    Where-Object { $_.Name -in @('__pycache__', '.pytest_cache') -or $_.Extension -in @('.pyc', '.pyo') } |
    Sort-Object { $_.FullName.Length } -Descending
foreach ($j in $bridgeJunk) {
    if (Test-Path -LiteralPath $j.FullName) { Remove-Item -LiteralPath $j.FullName -Recurse -Force -ErrorAction SilentlyContinue }
}

# 3.4 完整性检查
Write-Step '4/6 校验组装结果'
foreach ($rel in @($jarName, 'bootstrap.ps1', 'start.sh', '说明.txt', '启动服务.bat',
                   'init-mysql.bat', 'init-mysql.sh', 'schema-mysql.sql',
                   'python-bridge\bridge.py', 'python-core\superstar\__init__.py',
                   'python-core\requirements.txt')) {
    if (-not (Test-Path -LiteralPath (Join-Path $stageDir $rel) -PathType Leaf)) {
        throw "组装目录缺少必要文件: $rel"
    }
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$jarZip = [IO.Compression.ZipFile]::OpenRead((Join-Path $stageDir $jarName))
try {
    if ($null -eq $jarZip.GetEntry('BOOT-INF/classes/static/index.html')) {
        throw '后端 jar 中没有找到内嵌前端 BOOT-INF/classes/static/index.html'
    }
} finally { $jarZip.Dispose() }
$leftovers = @(Get-ChildItem -LiteralPath $stageDir -Recurse -Force | Where-Object {
    $_.Name -in @('__pycache__', 'config.ini', 'Thumbs.db', '.DS_Store') -or
    $_.Extension -in @('.pyc', '.pyo') -or
    ($_.PSIsContainer -and $_.FullName -ieq (Join-Path $stageDir 'python-core\data'))
})
if ($leftovers.Count -gt 0) {
    throw "组装目录里仍有应排除的运行期文件: $($leftovers[0].FullName)"
}
Write-Host '校验通过：无运行期数据/配置/缓存残留，前端已内嵌进 jar。'

# ---------------------------------------------------------------- 4. 全量 zip ----
Write-Step '5/6 生成完整 zip 与 GitHub Release 分卷'
$zipPath = Join-Path $distDir 'SuperStarWeb-portable.zip'
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
[IO.Compression.ZipFile]::CreateFromDirectory(
    $stageDir, $zipPath, [IO.Compression.CompressionLevel]::Optimal, $false)
$zipSize = (Get-Item -LiteralPath $zipPath).Length
Write-Host "完整包: $zipPath ($([Math]::Round($zipSize / 1MB, 2)) MB)"

# 4.1 切分：纯二进制分卷，每卷 <= PartBytes（默认 24,000,000 字节 < 25MB）
$releaseDir = Join-Path $distDir 'release'
if (Test-Path -LiteralPath $releaseDir) { Remove-Item -LiteralPath $releaseDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
$inStream = [IO.File]::OpenRead($zipPath)
try {
    $remaining = [long]$zipSize
    $partIndex = 1
    $buf = New-Object byte[] 1048576
    while ($remaining -gt 0) {
        $partName = 'SuperStarWeb-portable.zip.{0:D3}' -f $partIndex
        $partPath = Join-Path $releaseDir $partName
        $want = [long][Math]::Min([long]$PartBytes, [long]$remaining)
        $outStream = [IO.File]::Open($partPath, [IO.FileMode]::Create)
        try {
            $copied = 0L
            while ($copied -lt $want) {
                $chunk = [int][Math]::Min([long]$buf.Length, [long]($want - $copied))
                $n = $inStream.Read($buf, 0, $chunk)
                if ($n -le 0) { break }
                $outStream.Write($buf, 0, $n)
                $copied += $n
            }
            if ($copied -ne $want) { throw "写入分卷 $partName 不完整（$copied / $want）" }
        } finally { $outStream.Close() }
        $remaining -= $want
        $partIndex++
    }
} finally { $inStream.Close() }

# 4.2 附带合并解压脚本与说明
foreach ($name in @('join-and-extract.bat', 'join-and-extract.ps1', 'join-and-extract.sh')) {
    $src = Join-Path $tplDir $name
    if (-not (Test-Path -LiteralPath $src)) { throw "缺少分卷解压模板: $src" }
    Copy-Item -LiteralPath $src -Destination (Join-Path $releaseDir $name) -Force
}
To-Lf (Join-Path $releaseDir 'join-and-extract.sh')
$readmeText = @"
GitHub Release 分卷包使用说明
================================

1. 把本目录里的全部文件（SuperStarWeb-portable.zip.001 / .002 / ...、
   join-and-extract.*、SHA256SUMS.txt）下载到同一个文件夹。
   *.zip.0xx 是同一个 zip 的二进制分卷，缺一不可，不要单独解压。

2. 合并并解压：
   - Windows：双击 join-and-extract.bat
   - Linux / macOS：在当前目录执行  bash join-and-extract.sh
   脚本会自动按编号合并分卷，解压得到 SuperStarWeb 文件夹，然后删除临时合并的 zip。

3. 运行：
   - Windows：双击 SuperStarWeb\启动服务.bat
   - Linux / macOS：bash SuperStarWeb/start.sh

4. 校验（可选）：
   Windows PowerShell:  Get-FileHash .\SuperStarWeb-portable.zip.001 -Algorithm SHA256
   Linux:              sha256sum -c SHA256SUMS.txt
"@
Write-TextFile (Join-Path $releaseDir '解压说明.txt') ($readmeText -replace "`r`n", "`n") $true

# 4.3 校验分卷大小并生成 SHA256SUMS
$releaseFiles = Get-ChildItem -LiteralPath $releaseDir -File | Sort-Object Name
foreach ($f in $releaseFiles) {
    if ($f.Length -ge $ReleaseLimit) {
        throw "Release 资产 $($f.Name) 大小 $($f.Length) 字节，超过 GitHub 单文件 25MB 限制"
    }
}
$hashLines = @()
foreach ($f in $releaseFiles) {
    $h = (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash.ToLower()
    $hashLines += "$h  $($f.Name)"
}
Write-TextFile (Join-Path $releaseDir 'SHA256SUMS.txt') (($hashLines -join "`n") + "`n") $false

# ---------------------------------------------------------------- 5. 更新展开目录 ----
# 如果旧服务正在运行占用 jar，目录改名可能失败：此时 zip/release 已经是最新，保留 .new 即可。
$liveDir = Join-Path $distDir 'SuperStarWeb'
if (Test-Path -LiteralPath $liveDir) {
    $oldDir = Join-Path $distDir ('SuperStarWeb.old-' + [DateTime]::Now.ToString('yyyyMMddHHmmss'))
    $oldLeaf = Split-Path -Leaf $oldDir
    try {
        Rename-Item -LiteralPath $liveDir -NewName $oldLeaf -ErrorAction Stop
        try {
            Rename-Item -LiteralPath $stageDir -NewName 'SuperStarWeb' -ErrorAction Stop
        } catch {
            if (Test-Path -LiteralPath $oldDir) { Rename-Item -LiteralPath $oldDir -NewName 'SuperStarWeb' -ErrorAction SilentlyContinue }
            throw
        }
        Remove-Item -LiteralPath $oldDir -Recurse -Force -ErrorAction SilentlyContinue
    } catch {
        Write-Warning "未能替换展开目录 dist\SuperStarWeb（可能服务正在运行占用文件）。新版本已保留在 dist\SuperStarWeb.new，zip 和 release 分卷已是最新。`n$($_.Exception.Message)"
    }
} else {
    Rename-Item -LiteralPath $stageDir -NewName 'SuperStarWeb' -ErrorAction Stop
}

# ---------------------------------------------------------------- 6. 汇总 ----
Write-Step '6/6 打包完成'
Write-Host "本地完整包（36MB 左右，仅供本地/手动分发，不适合直接传 GitHub Release）："
Write-Host "  $zipPath  ($([Math]::Round($zipSize / 1MB, 2)) MB)"
Write-Host ""
Write-Host "GitHub Release 上传目录（每个文件均 < 25MB，上传里面全部文件）：" -ForegroundColor Green
Write-Host "  $releaseDir"
Get-ChildItem -LiteralPath $releaseDir -File | Sort-Object Name | ForEach-Object {
    Write-Host ("  {0,-34} {1,8:N2} MB" -f $_.Name, ($_.Length / 1MB))
}
Write-Host ""
Write-Host "分卷上限: $([Math]::Round($PartBytes / 1000000, 2)) MB/卷" -ForegroundColor DarkGray
