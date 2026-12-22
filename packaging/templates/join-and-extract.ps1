# 合并 GitHub Release 分卷并解压（和分卷放在同一目录，双击 join-and-extract.bat）
$ErrorActionPreference = 'Stop'
$Dir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location -LiteralPath $Dir
try {
    $parts = @(Get-ChildItem -LiteralPath $Dir -Filter 'SuperStarWeb-portable.zip.0*' -File | Sort-Object Name)
    if ($parts.Count -eq 0) { throw '未找到分卷文件 SuperStarWeb-portable.zip.001 ...' }
    $joined = Join-Path $Dir '_SuperStarWeb-joined.zip'
    if (Test-Path -LiteralPath $joined) { Remove-Item -LiteralPath $joined -Force }
    $out = [IO.File]::Open($joined, 'Create')
    try {
        foreach ($p in $parts) {
            $in = [IO.File]::OpenRead($p.FullName)
            try { $in.CopyTo($out) } finally { $in.Close() }
        }
    } finally { $out.Close() }
    $dest = Join-Path $Dir 'SuperStarWeb'
    if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
    Expand-Archive -LiteralPath $joined -DestinationPath $dest -Force
    Remove-Item -LiteralPath $joined -Force
    Write-Host '[OK] 已解压到 SuperStarWeb 文件夹，双击其中的「启动服务.bat」即可运行。' -ForegroundColor Green
} catch {
    Write-Host "[失败] $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
