"""修 429：停止任务要落库、启动时清理僵尸任务。

运行：R:\\python\\python.exe -X utf8 R:\\SuperStarWebService\\tools\\fix_quota.py
"""
from pathlib import Path

P = Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\service\TaskService.java")
s = P.read_text(encoding="utf-8")

# 1) stop：杀进程 + 状态置 STOPPED（否则会一直占着配额）
if 'setStatus("STOPPED")' not in s:
    s = s.replace('''    public void stop(Long taskId) {
        Process p = running.get(taskId);
        if (p != null) {''',
'''    public void stop(Long taskId) {
        Process p = running.get(taskId);
        // 先把状态落成 STOPPED：不然这一条会一直算在“并发占用”里，导致后续 429
        try {
            TaskEntity t = taskMapper.selectById(taskId);
            if (t != null && ("RUNNING".equals(t.getStatus()) || "PENDING".equals(t.getStatus()))) {
                t.setStatus("STOPPED");
                t.setFinishedAt(java.time.LocalDateTime.now());
                taskMapper.updateById(t);
            }
        } catch (Exception ignored) {
        }
        if (p != null) {''', 1)

# 2) 启动清理：进程已经不在的 RUNNING/PENDING 一律置 STOPPED
if "reapStale" not in s:
    s = s.replace('''    @PreDestroy
    public void shutdown() {''',
'''    /** 启动时清理僵尸任务：进程不在了却还是 RUNNING/PENDING 的，置为 STOPPED。 */
    @jakarta.annotation.PostConstruct
    public void reapStale() {
        try {
            java.util.List<TaskEntity> list = taskMapper.selectList(
                    new QueryWrapper<TaskEntity>().in("status", java.util.List.of("RUNNING", "PENDING")));
            int n = 0;
            for (TaskEntity t : list) {
                boolean alive = t.getPid() != null
                        && ProcessHandle.of(t.getPid()).map(ProcessHandle::isAlive).orElse(false);
                if (!alive) {
                    t.setStatus("STOPPED");
                    t.setFinishedAt(java.time.LocalDateTime.now());
                    t.setErrorMsg("进程已退出，启动时自动回收");
                    taskMapper.updateById(t);
                    n++;
                }
            }
            if (n > 0) log.info("启动清理：{} 个僵尸任务已置为 STOPPED", n);
        } catch (Exception e) {
            log.debug("启动清理失败: {}", e.toString());
        }
    }

    @PreDestroy
    public void shutdown() {''', 1)

P.write_text(s, encoding="utf-8")
print("TaskService patched")
