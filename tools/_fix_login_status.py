import pathlib

BE = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web")
LG = pathlib.Path(r"R:\SuperStar\superstar\login.py")

# ---------- 1) 后端：finally 不再用退出码覆盖已判定的状态 ----------
p = BE / "service/TaskService.java"
s = p.read_text(encoding="utf-8")
old = '''            int code = proc.waitFor();
            task.setStatus(code == 0 ? "DONE" : "FAILED");'''
new = '''            int code = proc.waitFor();
            // 状态可能已由 task 事件写成 FAILED/DONE；别用退出码覆盖
            TaskEntity latest0 = taskMapper.selectById(taskId);
            if (latest0 != null && ("DONE".equals(latest0.getStatus())
                    || "FAILED".equals(latest0.getStatus())
                    || "STOPPED".equals(latest0.getStatus()))) {
                task.setStatus(latest0.getStatus());
            } else {
                task.setStatus(code == 0 ? "DONE" : "FAILED");
            }'''
if old in s:
    s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("TaskService finally 不再覆盖状态")
else:
    print("!! TaskService 锚点未命中")

# ---------- 2) 登录：api_login 过了但校验失败时的兜底 ----------
s = LG.read_text(encoding="utf-8")
if "登录兜底" not in s:
    old2 = '''                    log.warning("%s 未拿到有效会话", fn.__name__)
                    last_msg = last_msg or f"{fn.__name__} 未拿到有效会话"'''
    new2 = '''                    log.warning("%s 未拿到有效会话", fn.__name__)
                    last_msg = last_msg or f"{fn.__name__} 未拿到有效会话"
                    # 登录兜底：密码校验已通过、cookie 也拿到了（有 _uid），
                    # 只是"验证页"没解析成功——直接当成功，避免误判密码错。
                    try:
                        ck = getattr(self.s, "s", None)
                        names = set(ck.cookies.keys()) if ck is not None else set()
                        if {"_uid", "vc3"} <= names or "_uid" in names:
                            self.s.save_cookies()
                            log.warning("校验页异常，但已拿到登录 cookie（_uid=%s），按成功处理",
                                        ck.cookies.get("_uid"))
                            return self.result
                    except Exception:  # noqa: BLE001
                        pass'''
    assert old2 in s, "login anchor missing"
    s = s.replace(old2, new2, 1)
    LG.write_text(s, encoding="utf-8")
    print("login.py 加 cookie 兜底")
