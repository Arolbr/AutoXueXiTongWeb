import pathlib

D = pathlib.Path(r"R:\SuperStarWebService\dist\SuperStarWeb")
p = D / "bootstrap.ps1"
s = p.read_text(encoding="utf-8-sig")

# ---------------- 1) 在启动 Java 之前插入 ngrok 处理 ----------------
anchor = '''Set-Location $Root
& $java "-Xmx1g" "-Dfile.encoding=UTF-8" -jar "superstar-web-0.1.0.jar" "--server.port=$port"'''

ngrok_block = '''# ---------- 10. ngrok 公网穿透（检测到才启用） ----------
function Find-Ngrok {
    $cmd = Get-Command ngrok -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($p in @(
        "R:\\RustTools\\ngrok\\ngrok.exe",
        "R:\\ngrok\\ngrok.exe",
        "$env:LOCALAPPDATA\\Microsoft\\WindowsApps\\ngrok.exe",
        "$env:LOCALAPPDATA\\ngrok\\ngrok.exe",
        "$Root\\tools\\ngrok.exe"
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
'''

assert anchor in s, "锚点未命中"
if "Find-Ngrok" not in s:
    s = s.replace(anchor, ngrok_block.rstrip(), 1)
    p.write_bytes(b"\xef\xbb\xbf" + s.replace("\r\n", "\n").replace("\n", "\r\n").encode("utf-8"))
    print("bootstrap.ps1: 已插入 ngrok 检测与启动")
else:
    print("已存在 ngrok 段")

# ---------------- 2) start.sh 同步 ----------------
sh = D / "start.sh"
if sh.exists():
    t = sh.read_text(encoding="utf-8")
    if "ngrok" not in t:
        marker = 'exec java -Xmx1g -Dfile.encoding=UTF-8 -jar superstar-web-0.1.0.jar --server.port="${PORT}"'
        add = '''# ---- ngrok 公网穿透（检测到才启用） ----
NGROK_PID=""
if command -v ngrok >/dev/null 2>&1; then
  echo "[通过] ngrok: $(ngrok version 2>/dev/null | head -1)"
  ngrok http "$PORT" --log stdout --log-level warn >/dev/null 2>&1 &
  NGROK_PID=$!
  PUBLIC=""
  for i in $(seq 1 15); do
    sleep 1
    PUBLIC=$(curl -s --max-time 2 http://127.0.0.1:4040/api/tunnels 2>/dev/null | grep -o '"public_url":"https:[^"]*"' | head -1 | sed 's/.*"https:/https:/; s/"$//')
    [ -n "$PUBLIC" ] && break
  done
  if [ -n "$PUBLIC" ]; then echo "  公网访问:   ${PUBLIC}/"; else echo "[注意] ngrok 未给出公网地址（可能未登录：ngrok config add-authtoken TOKEN）"; fi
else
  echo "[跳过] 未检测到 ngrok，公网穿透不启用"
fi

trap '[ -n "$NGROK_PID" ] && kill "$NGROK_PID" 2>/dev/null' EXIT
''' + marker
        t = t.replace(marker, add, 1)
        sh.write_text(t, encoding="utf-8")
        print("start.sh: 已加入 ngrok")

# ---------------- 3) 说明.txt ----------------
readme = D / "说明.txt"
if readme.exists():
    t = readme.read_text(encoding="utf-8")
    if "ngrok" not in t:
        t += '''

公网访问（可选）
  安装 ngrok 并配置 authtoken：
      winget install ngrok.ngrok
      ngrok config add-authtoken <你的TOKEN>
  启动脚本检测到 ngrok 会自动执行 ngrok http <端口>，
  并把公网地址打印出来（https://xxxx.ngrok-free.app/）。
  没装 ngrok 就只提供本机/局域网访问，不影响使用。
'''
        readme.write_text(t, encoding="utf-8")
        print("说明.txt 已补 ngrok 用法")
