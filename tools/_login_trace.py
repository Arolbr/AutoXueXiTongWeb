import pathlib

LG = pathlib.Path(r"R:\SuperStar\superstar\login.py")
BR = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")

# ---------------- 1) login.py：每一步打点（带耗时） ----------------
s = LG.read_text(encoding="utf-8")

if "step_timer" not in s:
    s = s.replace("    def run(self, force: bool = False) -> dict[str, Any]:",
'''    def _t(self, name: str, t0: float) -> None:
        log.info("  登录·%s 完成（%.1fs）", name, time.time() - t0)

    def run(self, force: bool = False) -> dict[str, Any]:''', 1)

    # _prime
    s = s.replace('''    def _prime(self) -> None:''',
'''    def _prime(self) -> None:
        _t0 = time.time()''', 1)
    s = s.replace('''    def _fanyalogin(self''', '''    def _fanyalogin(self''', 1)

    # 在各方法结束时打一行（用 return 前插入不可靠，改为方法开头记录 + run 里统计）
    s = s.replace('''        last_err: Exception | None = None''',
'''        log.info("登录流程开始（force=%s，模式=%s）", force, self.cfg.account.captcha_mode)
        last_err: Exception | None = None''', 1)

    s = s.replace('''                log.info("尝试登录方式: %s", fn.__name__)''',
'''                _t1 = time.time()
                log.info("尝试登录方式: %s", fn.__name__)''', 1)

    s = s.replace('''                if fn():''',
'''                if fn():
                    log.info("  %s 返回 True（%.1fs）", fn.__name__, time.time() - _t1)''', 1)

    s = s.replace('''                    if self._verify():''',
'''                    _t2 = time.time()
                    if self._verify():
                        log.info("  会话校验通过（%.1fs）", time.time() - _t2)''', 1)
    LG.write_text(s, encoding="utf-8")
    print("login.py 加分步耗时日志")

# ---------------- 2) bridge.do_login：整体看门狗 110 秒 ----------------
s = BR.read_text(encoding="utf-8")
if "登录看门狗" not in s:
    old = '''        session = ChaoxingSession(cfg)
        info = Login(session, cfg).run(force=True) or {}'''
    new = '''        session = ChaoxingSession(cfg)
        # 登录看门狗：110 秒还没结果就明确报错，别让前端干等
        import threading as _th

        _box: dict = {}

        def _do() -> None:
            try:
                _box["info"] = Login(session, cfg).run(force=True) or {}
            except BaseException as _e:  # noqa: BLE001
                _box["err"] = _e

        _t = _th.Thread(target=_do, daemon=True)
        _t.start()
        _t.join(110)
        if _t.is_alive():
            emit(type="login", ok=False,
                 error="登录超时：110 秒内学习通没有返回（可能卡在验证码或网络）",
                 detail="login watchdog timeout", code="E1002")
            return
        if "err" in _box:
            raise _box["err"]
        info = _box.get("info") or {}'''
    assert old in s, "do_login anchor missing"
    s = s.replace(old, new, 1)
    BR.write_text(s, encoding="utf-8")
    print("do_login 加 110s 看门狗")
