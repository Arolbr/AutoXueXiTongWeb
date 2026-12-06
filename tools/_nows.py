import pathlib
import re

FE = pathlib.Path(r"R:\SuperStarWebService\frontend")

# ---------------- 1) connectTask 支持 onOpen（每次重连后回填） ----------------
p = FE / "src" / "ws.ts"
s = p.read_text(encoding="utf-8")
if "onOpen" not in s:
    m = re.search(r"export function connectTask\([^)]*\)[^{]*\{", s, flags=re.S)
    s = s.replace("  onState?: (s: WsState) => void\n): () => void {",
                  "  onState?: (s: WsState) => void,\n  onOpen?: () => void\n): () => void {", 1)
    s = s.replace('ws.onopen = () => { retry = 0; onState?.("open"); };',
                  'ws.onopen = () => { retry = 0; onState?.("open"); onOpen?.(); };', 1)
    p.write_text(s, encoding="utf-8")
    print("ws.ts connectTask 支持 onOpen")

# ---------------- 2) TaskDetail：去掉轮询，改纯 WS ----------------
p = FE / "src" / "views" / "TaskDetail.vue"
s = p.read_text(encoding="utf-8")

# 2.1 连接时带上 onOpen 回填
s = s.replace("close = connectTask(props.taskId, (e: any) => apply(e, true), (st) => { wsState.value = st; });",
              "close = connectTask(props.taskId, (e: any) => apply(e, true),\n"
              "      (st) => { wsState.value = st; },\n"
              "      () => { loadEvents(); });   // 每次(重)连都回填一次，补上断线期间的日志", 1)

# 2.2 去掉轮询定时器
s = re.sub(r"onMounted\(\(\) => \{\s*timer = window\.setInterval\(pollQueue, 3000\);\s*\}\);",
           "onMounted(() => { /* 纯 WebSocket：不再轮询 */ });", s, count=1)
s = re.sub(r"let timer: number \| undefined;\s*", "", s, count=1)
s = re.sub(r"if \(timer\) window\.clearInterval\(timer\);", "", s, count=1)

# 2.3 pollQueue 改名为 syncStatus，只由状态事件/回填触发（保留函数，避免未定义）
s = s.replace("async function pollQueue() {", "async function syncStatus() {", 1)
s = s.replace("    await loadEvents();   // 每 3 秒同步一次日志/进度，进入即开始刷新", "", 1)
s = s.replace("    await pollQueue();", "    await syncStatus();", 1)
s = s.replace("  await pollQueue();", "  await syncStatus();", 1)

p.write_text(s, encoding="utf-8")
print("TaskDetail 去轮询")

# ---------------- 3) TaskList：去掉 10 秒轮询，纯 WS + 手动刷新 ----------------
p = FE / "src" / "views" / "TaskList.vue"
s = p.read_text(encoding="utf-8")
if "setInterval" in s:
    s = s.replace("  timer = window.setInterval(refresh, 10000);  // 兜底轮询（WS 掉了也不至于停更）",
                  "  // 纯 WebSocket：状态变化由 /ws/user 推送，不再轮询")
    p.write_text(s, encoding="utf-8")
    print("TaskList 去轮询")
