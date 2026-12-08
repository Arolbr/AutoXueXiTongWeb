import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
s = p.read_text(encoding="utf-8")

# 1) 自动阶段：每步打日志
s = s.replace('''    for rnd in range(1, max_auto + 1):
        img = _grab(session, referer, player, tries=1)''',
'''    for rnd in range(1, max_auto + 1):
        log.info("验证码[%d/%d] 取图…", rnd, max_auto)
        img = _grab(session, referer, player, tries=1)''', 1)

s = s.replace('''        fetch_fail = 0
        code = recognize(img)''',
'''        fetch_fail = 0
        log.info("验证码[%d/%d] 识别中（图 %d KB）…", rnd, max_auto, max(1, len(img) // 1024))
        code = recognize(img)
        log.info("验证码识别结果: %s", code or "空")''', 1)

# 2) 非交互环境：有 PROMPT_HOOK 就走网页弹窗，别直接放弃
s = s.replace('''    try:
        interactive = bool(sys.stdin) and sys.stdin.isatty()
    except Exception:  # noqa: BLE001
        interactive = False
    if not interactive:
        log.error("当前不是交互式终端，无法手动输入验证码；请在命令行窗口里直接运行 run.bat")
        return False''',
'''    try:
        interactive = bool(sys.stdin) and sys.stdin.isatty()
    except Exception:  # noqa: BLE001
        interactive = False
    hook = PROMPT_HOOK
    if not interactive and hook is None:
        log.error("当前不是交互式终端，无法手动输入验证码；请在命令行窗口里直接运行 run.bat")
        return False''', 1)

# 3) 人工阶段：优先用 hook（网页弹窗）
if "hook(" not in s.split("阶段二：人工兜底")[1][:800]:
    s = s.replace('''        img = _grab(session, referer, player)
        if not img:
            log.warning("第 %d 张验证码图没抓到（接口不给图）", prompts)''',
'''        img = _grab(session, referer, player)
        if not img:
            log.warning("第 %d 张验证码图没抓到（接口不给图）", prompts)''', 1)

p.write_text(s, encoding="utf-8")
print("captcha 加步进日志 + hook 优先")
