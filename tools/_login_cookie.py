import pathlib

BR = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")
BE = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web")

# ---------------- 1) bridge：登录时安装验证码 hook + 阶段日志 ----------------
s = BR.read_text(encoding="utf-8")

if "set_prompt_hook(_captcha_hook)" not in s.split("def do_login")[1][:600]:
    s = s.replace('''        session = ChaoxingSession(cfg)
        info = Login(session, cfg).run(force=True) or {}''',
'''        # 关键：把"验证码"接到网页弹窗上，否则需要验证码时会卡在控制台输入
        set_prompt_hook(_captcha_hook)
        emit(type="log", level="INFO", code="", msg=f"开始登录：{username}")
        session = ChaoxingSession(cfg)
        info = Login(session, cfg).run(force=True) or {}''', 1)
    print("do_login 安装验证码 hook")

# 新增 check 命令：验证 cookie 是否还有效
if "def do_check" not in s:
    s = s.replace("def do_progress(", '''def do_check(config_text: str) -> None:
    """只用 cookie 校验登录态，不重新登录：给"代开任务前检查"用。"""
    try:
        import tempfile as _tf

        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        if config_text.strip():
            tmp = pathlib.Path(_tf.mkdtemp(prefix="ss-check-")) / "config.ini"
            tmp.write_text(config_text, encoding="utf-8")
            cfg = load(tmp)
        else:
            try:
                cfg = load(None)
            except Exception:
                cfg = Config()

        session = ChaoxingSession(cfg)
        info = Login(session, cfg).run(force=False) or {}
        name = info.get("name") or info.get("nick") or ""
        emit(type="check", ok=bool(name), name=name,
             uid=session.s.cookies.get("_uid", ""))
    except Exception as exc:  # noqa: BLE001
        emit(type="check", ok=False, error=f"{type(exc).__name__}: {exc}")


def do_progress(''', 1)

    s = s.replace('        elif action == "progress":',
'''        elif action == "check":
            threading.Thread(target=do_check, args=(str(cmd.get("config") or ""),),
                             daemon=True).start()
        elif action == "progress":''', 1)
    print("bridge 加 check 命令")

BR.write_text(s, encoding="utf-8")

# ---------------- 2) Java：TaskService.checkCookie ----------------
p = BE / "service/TaskService.java"
s = p.read_text(encoding="utf-8")
if "checkCookie" not in s:
    s = s.replace("    public Object progressOf(com.superstar.web.entity.AppUser user, String courseKey, boolean force) {",
'''    /** 检查某用户的 cookie 是否还有效（代开任务前用）。 */
    public boolean checkCookie(com.superstar.web.entity.AppUser user) {
        try {
            java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path f = dir.resolve("cookies-" + user.getId() + ".json");
            var root = json.createObjectNode();
            root.put("_username", user.getCxUsername());
            root.set("cookies", json.readTree(user.getCxCookies() == null ? "{}" : user.getCxCookies()));
            java.nio.file.Files.writeString(f, root.toString());

            com.fasterxml.jackson.databind.node.ObjectNode cfg =
                    (com.fasterxml.jackson.databind.node.ObjectNode) configService.get(user.getCxUsername()).deepCopy();
            cfg.set("course_ids", json.createArrayNode());
            String ini = iniBuilder.build(user.getCxUsername(), cfg, "");
            String p0 = f.toAbsolutePath().toString().replace("\\\\", "/");
            ini = ini.replaceAll("(?m)^cookie_file =.*$", "cookie_file = " + p0);
            if (!ini.contains("cookie_file")) {
                ini = ini.replace("[storage]", "[storage]\\ncookie_file = " + p0);
            }

            ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridge);
            pb.directory(new File("."));
            pb.redirectErrorStream(true);
            pb.environment().put("SUPERSTAR_HOME", superstarHome);
            Process proc = pb.start();
            var w = new BufferedWriter(new java.io.OutputStreamWriter(
                    proc.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
            w.write(json.writeValueAsString(Map.of("cmd", "check", "config", ini)));
            w.write("\\n");
            w.flush();

            long deadline = System.currentTimeMillis() + 60_000;
            try (var r = new BufferedReader(new java.io.InputStreamReader(
                    proc.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while (System.currentTimeMillis() < deadline && (line = r.readLine()) != null) {
                    if (line.contains("\\"check\\"") && line.contains("\\"type\\"")) {
                        var node = json.readTree(line);
                        return node.path("ok").asBoolean(false);
                    }
                }
            } finally {
                proc.destroyForcibly();
            }
        } catch (Exception e) {
            log.warn("检查 cookie 失败: {}", e.toString());
        }
        return false;
    }

    public Object progressOf(com.superstar.web.entity.AppUser user, String courseKey, boolean force) {''', 1)
    p.write_text(s, encoding="utf-8")
    print("TaskService.checkCookie")

# ---------------- 3) 管理端代开前校验 ----------------
p = BE / "controller/AdminController.java"
s = p.read_text(encoding="utf-8")
if "checkCookie" not in s:
    s = s.replace('''        ObjectNode cfg = (ObjectNode) configService.get(target.getCxUsername()).deepCopy();
        if (body.has("courseIds")) cfg.set("course_ids", body.get("courseIds"));''',
'''        // 代开前先确认这个用户的登录态还有效
        if (!taskService.checkCookie(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该用户的登录已失效，请让他在用户端重新登录一次后再代开任务");
        }

        ObjectNode cfg = (ObjectNode) configService.get(target.getCxUsername()).deepCopy();
        if (body.has("courseIds")) cfg.set("course_ids", body.get("courseIds"));''', 1)
    p.write_text(s, encoding="utf-8")
    print("AdminController 代开前校验 cookie")
