#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"

# ---- 环境检测 ----
need_pkgs="requests lxml rich websocket PIL numpy cryptography"
py="${SUPERSTAR_PYTHON:-}"
if [ -z "$py" ]; then
  for c in python3 python; do command -v "$c" >/dev/null 2>&1 && py="$c" && break; done
fi
if [ -z "$py" ]; then
  echo "[缺失] 未找到 python3，请先安装：sudo apt install python3 python3-pip"; exit 1
fi
if ! $py -c "import $need_pkgs" >/dev/null 2>&1; then
  echo "[信息] 安装 Python 依赖..."
  $py -m pip install --quiet -r ./python-core/requirements.txt || \
  $py -m pip install --quiet requests lxml rich websocket-client pillow numpy cryptography
fi
$py -c "import $need_pkgs" >/dev/null 2>&1 && echo "[通过] Python 依赖齐全" || echo "[注意] 部分依赖缺失"

command -v java >/dev/null 2>&1 && echo "[通过] Java: $(java -version 2>&1 | head -1)" || { echo "[缺失] 未找到 java"; exit 1; }
command -v google-chrome >/dev/null 2>&1 || command -v chromium >/dev/null 2>&1 && echo "[通过] 浏览器已安装" || echo "[注意] 未找到 Chrome/Chromium"

export SUPERSTAR_HOME="${SUPERSTAR_HOME:-$(pwd)/python-core}"
export SUPERSTAR_BRIDGE="${SUPERSTAR_BRIDGE:-$(pwd)/python-bridge/bridge.py}"
export SUPERSTAR_PYTHON="$py"
export DB_USER="${DB_USER:-superstar}"
export DB_PASSWORD="${DB_PASSWORD:-superstar}"
PORT="${PORT:-7080}"

cat <<'LOGO'

  ██╗  ██╗ █████╗ ███╗   ██╗ █████╗ ██████╗ ███████╗
  ██║ ██╔╝██╔══██╗████╗  ██║██╔══██╗██╔══██╗██╔════╝
  █████╔╝ ███████║██╔██╗ ██║███████║██║  ██║█████╗
  ██╔═██╗ ██╔══██║██║╚██╗██║██╔══██║██║  ██║██╔══╝
  ██║  ██╗██║  ██║██║ ╚████║██║  ██║██████╔╝███████╗
  ╚═╝  ╚═╝╚═╝  ╚═╝╚═╝  ╚═══╝╚═╝  ╚═╝╚═════╝ ╚══════╝
        SuperStar Web  ·  Kanade-2.11 version

LOGO

IP=$(hostname -I 2>/dev/null | awk '{print $1}')
echo "==============================================="
echo "  前端地址:   http://127.0.0.1:${PORT}/"
echo "  后端接口:   http://127.0.0.1:${PORT}/api"
echo "  服务端口:   ${PORT}"
[ -n "$IP" ] && echo "  局域网访问: http://${IP}:${PORT}/"
echo "==============================================="
echo

# ---- ngrok 公网穿透（检测到才启用） ----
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
exec java -Xmx1g -Dfile.encoding=UTF-8 -jar superstar-web-0.1.5.jar --server.port="${PORT}"
