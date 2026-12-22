import pathlib

ROOTS = [pathlib.Path(r"R:\SuperStar\superstar"), pathlib.Path(r"R:\SuperStarWebService\python-core\superstar")]

for root in ROOTS:
    p = root / "browser.py"
    s = p.read_text(encoding="utf-8")
    old = '''            for k in ("验证码", "安全验证", "操作异常", "请完成验证", "antispider", "滑动验证")'''
    new = '''            for k in ("验证码", "安全验证", "操作异常", "请完成验证", "antispider", "滑动验证",
                      "多终端登录", "异常学习", "账号存在异常", "操作频繁", "访问受限")'''
    if old in s:
        s = s.replace(old, new, 1)
        print(f"{root.parent.name}/browser.py: page_blocked 增加风控关键词")
    # 独立的风控提示页判定（detect.chaoxing.com / monitor_temp）
    if "def page_risk_notice" not in s:
        s = s.replace('''    def page_blocked(self) -> bool:''',
'''    def page_risk_notice(self) -> str:
        """是否被学习通风控提示页拦下（detect.chaoxing.com/api/monitor_temp）。
        返回提示原文（截断），没有则返回空串。"""
        try:
            txt = self.page_text(600)
        except Exception:  # noqa: BLE001
            return ""
        for k in ("多终端登录", "异常学习", "账号存在异常", "操作频繁", "访问受限"):
            if k in txt:
                return txt[:200]
        return ""

    def page_blocked(self) -> bool:''', 1)
        print(f"{root.parent.name}/browser.py: 增加 page_risk_notice")
    p.write_text(s, encoding="utf-8")

    q = root / "quiz.py"
    s = q.read_text(encoding="utf-8")
    old2 = '''def _no_items_message(player: Any, where: str) -> str:
    if player.page_face_required():'''
    new2 = '''def _no_items_message(player: Any, where: str) -> str:
    try:
        risk = player.page_risk_notice() if hasattr(player, "page_risk_notice") else ""
    except Exception:  # noqa: BLE001
        risk = ""
    if risk:
        return f"被学习通风控拦截（{risk}）——请停止任务，稍后再试"
    if player.page_face_required():'''
    if old2 in s:
        s = s.replace(old2, new2, 1)
        print(f"{root.parent.name}/quiz.py: 风控提示优先报出原文")
    q.write_text(s, encoding="utf-8")
print("done")
