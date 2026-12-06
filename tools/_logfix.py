import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")

# 1) apply 增加来源标记：WS 推来的 log 不再直接追加（改由轮询统一重建，避免重复）
s = s.replace('''function apply(evt: any) {''',
'''function apply(evt: any, fromWs = false) {''', 1)

s = s.replace('''  } else if (evt.type === "log") {
    logs.value = [...logs.value.slice(-499), `[${evt.level}] ${evt.msg}`];''',
'''  } else if (evt.type === "log") {
    // 日志统一由轮询重建（见 pollQueue），WS 只负责 lane/status/captcha 这些实时项
    if (!fromWs) logs.value = [...logs.value.slice(-499), `[${evt.level}] ${evt.msg}`];''', 1)

# 2) 轮询时整体重建日志（按 seq 顺序，去重且与数据库一致）
old = '''  // 只补"还没处理过"的事件，靠 seq 去重（WS 推过的不会重复计入）
  for (const e of evts as any[]) {
    const seq = Number(e.seq || 0);
    if (seq && seenSeq.has(seq)) continue;
    if (seq) seenSeq.add(seq);
    if (seq > lastSeq) lastSeq = seq;
    try { apply(JSON.parse(e.payload)); } catch { /* 忽略坏行 */ }
  }'''
new = '''  // 日志：按 seq 顺序整体重建（保证两端看到的一样、且不重复）
  const rebuilt: string[] = [];
  for (const e of evts as any[]) {
    let obj: any;
    try { obj = JSON.parse(e.payload); } catch { continue; }
    if (obj.type === "log") {
      rebuilt.push(`[${obj.level}] ${obj.msg}`);
    } else if (obj.type === "task") {
      rebuilt.push(`== 任务结束：${obj.status} ==`);
    } else {
      // 非日志事件：只在第一次见到时应用（lane/captcha/scan/status 等）
      const seq = Number(e.seq || 0);
      if (!seq || !seenSeq.has(seq)) {
        if (seq) seenSeq.add(seq);
        apply(obj, false);
      }
    }
  }
  if (rebuilt.length) logs.value = rebuilt.slice(-500);'''
assert old in s
s = s.replace(old, new, 1)

# 3) WS 回调标记来源
s = s.replace("close = connectTask(props.taskId, apply, (st) => { wsState.value = st; });",
              "close = connectTask(props.taskId, (e: any) => apply(e, true), (st) => { wsState.value = st; });", 1)

p.write_text(s, encoding="utf-8")
print("日志改为轮询重建，WS 不再重复追加")
