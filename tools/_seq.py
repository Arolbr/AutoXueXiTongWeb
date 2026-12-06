import pathlib

ROOT = pathlib.Path(r"R:\SuperStarWebService")

# ---------- 1) 后端：广播时带上 seq ----------
p = ROOT / "backend/src/main/java/com/superstar/web/service/TaskService.java"
s = p.read_text(encoding="utf-8")
if "putSeqForBroadcast" not in s:
    s = s.replace('''            eventMapper.insert(ev);
            socket.broadcast(taskId, line);''',
'''            eventMapper.insert(ev);
            // 广播时补上 seq：前端才能增量追加、不重复
            String out = line;
            try {
                var node2 = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(line);
                node2.put("seq", seq);
                out = node2.toString();
            } catch (Exception ignored) {
            }
            socket.broadcast(taskId, out);''', 1)
    s = s.replace("    public int runningCount() {", "    private void putSeqForBroadcast() { }\n\n    public int runningCount() {", 1)
    p.write_text(s, encoding="utf-8")
    print("后端广播带 seq")

# ---------- 2) 前端：WS 按 seq 增量追加 ----------
p = ROOT / "frontend/src/views/TaskDetail.vue"
s = p.read_text(encoding="utf-8")

s = s.replace('''  } else if (evt.type === "log") {
    // 日志统一由轮询重建（见 pollQueue），WS 只负责 lane/status/captcha 这些实时项
    if (!fromWs) logs.value = [...logs.value.slice(-499), `[${evt.level}] ${evt.msg}`];''',
'''  } else if (evt.type === "log") {
    if (fromWs) {
      // WS 带 seq：只追加比已知更大的，天然去重
      const seq = Number(evt.seq || 0);
      if (!seq || seq <= lastSeq) return;
      lastSeq = seq;
      seenSeq.add(seq);
    }
    logs.value = [...logs.value.slice(-499), `[${evt.level}] ${evt.msg}`];''', 1)

# 轮询重建时同步 lastSeq
s = s.replace('''  if (rebuilt.length) logs.value = rebuilt.slice(-500);''',
'''  if (rebuilt.length) logs.value = rebuilt.slice(-500);
  const maxSeq = (evts as any[]).reduce((m, e) => Math.max(m, Number(e.seq || 0)), 0);
  if (maxSeq > lastSeq) lastSeq = maxSeq;''', 1)
p.write_text(s, encoding="utf-8")
print("前端按 seq 增量追加")
