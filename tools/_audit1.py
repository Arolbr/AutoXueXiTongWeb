import pathlib

ROOT = pathlib.Path(r"R:\SuperStarWebService")
BE = ROOT / "backend/src/main/java/com/superstar/web"

# 1) TaskService：按用户停掉所有在跑的任务
p = BE / "service/TaskService.java"
s = p.read_text(encoding="utf-8")
if "stopAllOfUser" not in s:
    s = s.replace("    public boolean deleteTask(Long taskId) {",
'''    /** 停掉某个用户所有在跑/排队中的任务（封禁、停权时用）。 */
    public int stopAllOfUser(Long userId) {
        int n = 0;
        for (TaskEntity t : taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq("user_id", userId).in("status", java.util.List.of("RUNNING", "PENDING")))) {
            try {
                stop(t.getId());
                n++;
            } catch (Exception ignored) {
            }
        }
        return n;
    }

    public boolean deleteTask(Long taskId) {''', 1)
    p.write_text(s, encoding="utf-8")
    print("TaskService.stopAllOfUser ok")

# 2) 封禁时顺带停掉他的任务
p = BE / "controller/AdminController.java"
s = p.read_text(encoding="utf-8")
if "stopAllOfUser" not in s:
    s = s.replace('''        u.setBanned(Boolean.TRUE.equals(body.get("banned")) ? 1 : 0);
        userMapper.updateById(u);
        return Map.of("ok", true, "banned", u.getBanned() == 1);''',
'''        u.setBanned(Boolean.TRUE.equals(body.get("banned")) ? 1 : 0);
        userMapper.updateById(u);
        if (u.getBanned() == 1) {
            int stopped = taskService.stopAllOfUser(u.getId());   // 封禁即停掉在跑的任务
            return Map.of("ok", true, "banned", true, "stopped", stopped);
        }
        return Map.of("ok", true, "banned", false);''', 1)
    p.write_text(s, encoding="utf-8")
    print("封禁即停止任务 ok")

# 3) 板块封禁时，只停对应泳道（若正在跑）
p = BE / "controller/AdminController.java"
s = p.read_text(encoding="utf-8")
if "denyModules" not in s and "CONTROL" not in s:
    pass
