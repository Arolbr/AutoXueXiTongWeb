import pathlib
import re

ROOT = pathlib.Path(r"R:\SuperStarWebService")
FE = ROOT / "frontend"
BE = ROOT / "backend/src/main/java/com/superstar/web"

# ---------------- 前端 ----------------
# 1) Admin.vue：去掉兜底轮询，改为"WS 连上就刷一次"
p = FE / "src/views/Admin.vue"
s = p.read_text(encoding="utf-8")
s = s.replace("  pollTimer = window.setInterval(() => { if (detailId.value === null) refresh(); }, 5000);",
              "  // 纯 WebSocket：不再轮询（连上/收到信号才刷新）")
s = s.replace("    (st) => { wsState.value = st; }", "    (st) => { wsState.value = st; if (st === \"open\") refresh(); }", 1)
s = re.sub(r"\s*if \(pollTimer\) window\.clearInterval\(pollTimer\);", "", s, count=1)
s = re.sub(r"let pollTimer: number \| undefined;\s*", "", s, count=1)
p.write_text(s, encoding="utf-8")
print("Admin.vue 去轮询")

# 2) TaskList.vue：WS 连上先刷一次
p = FE / "src/views/TaskList.vue"
s = p.read_text(encoding="utf-8")
if "connectUser(refresh" in s:
    s = s.replace("connectUser(refresh", "connectUser(refresh, (st: string) => { if (st === \"open\") refresh(); }", 1)
else:
    s = s.replace("closeWs = connectUser(() => refresh());",
                  "closeWs = connectUser(() => refresh(), (st: string) => { if (st === \"open\") refresh(); });", 1)
p.write_text(s, encoding="utf-8")
print("TaskList.vue WS 连上刷新")

# ---------------- 后端：补齐推送点 ----------------
p = BE / "service/TaskService.java"
s = p.read_text(encoding="utf-8")

# create：新任务进队列 → 通知管理员 + 该用户
if "新任务入队" not in s:
    s = s.replace("        pool.submit(() -> runTask(t.getId()));",
'''        try {
            admin.signal("queue");                       // 新任务入队：管理端列表实时更新
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        pool.submit(() -> runTask(t.getId()));''', 1)
    p.write_text(s, encoding="utf-8")
    print("create 推送")

# 改优先级 / 上移下移 → 通知管理员 + 该用户（队列位次变了）
if 'signal("queue")' in s and "priority 变更" not in s:
    s = s.replace('''        t.setPriorityChangedAt(java.time.LocalDateTime.now());
        taskMapper.updateById(t);''',
'''        t.setPriorityChangedAt(java.time.LocalDateTime.now());
        taskMapper.updateById(t);
        try {   // priority 变更：两端都要刷新队列顺序
            admin.signal("queue");
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }''', 1)
    s = s.replace('''        a.setPriorityChangedAt(java.time.LocalDateTime.now());
        b.setPriorityChangedAt(java.time.LocalDateTime.now());''',
'''        a.setPriorityChangedAt(java.time.LocalDateTime.now());
        b.setPriorityChangedAt(java.time.LocalDateTime.now());
        try {
            admin.signal("queue");
            if (a.getUserId() != null) userSocket.signal(a.getUserId(), "tasks");
            if (b.getUserId() != null && !b.getUserId().equals(a.getUserId())) {
                userSocket.signal(b.getUserId(), "tasks");
            }
        } catch (Exception ignored) {
        }''', 1)
    p.write_text(s, encoding="utf-8")
    print("priority/move 推送")

# 删除任务 → 通知
if "删除推送" not in s:
    s = s.replace('''        eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", taskId));
        return taskMapper.deleteById(taskId) > 0;''',
'''        eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", taskId));
        boolean gone = taskMapper.deleteById(taskId) > 0;
        try {   // 删除推送
            admin.signal("queue");
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        return gone;''', 1)
    p.write_text(s, encoding="utf-8")
    print("delete 推送")
