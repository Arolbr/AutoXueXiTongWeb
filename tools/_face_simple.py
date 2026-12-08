"""人脸日志简化 + 三次重试 + 失败转扫码；E1003 403 记住并跳过接口模式。"""
import pathlib
import re

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
TK = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")

# ================= 1) 人脸：简洁日志 + 3 次重试 =================
s = BR.read_text(encoding="utf-8")

start = s.index("        # ---- 优先自动：假摄像头 + 自动点\"开始验证\" ----")
end = s.index("        deadline = time.time() + minutes * 60", start)
new_block = '''        # ---- 自动核验：最多试 3 次，失败才转人工扫码 ----
        face_cfg = getattr(self.cfg, "face", None)
        y4m = os.environ.get("SUPERSTAR_FACE_Y4M") or (getattr(face_cfg, "y4m", "") or "")
        if y4m and Path(y4m).exists() and getattr(face_cfg, "auto_click", True):
            log.info("检测到人脸，开始自动核验…")
            per_try = max(10, int(getattr(face_cfg, "wait_seconds", 20) or 20))
            for attempt in range(1, 4):
                try:
                    self._eval(JS_FACE_CONFIRM, 8)
                except Exception:  # noqa: BLE001
                    pass
                t_end = time.time() + per_try
                while time.time() < t_end:
                    time.sleep(2)
                    if self._face_passed():
                        log.info("自动核验成功")
                        return True
                log.info("自动核验失败（第 %d/3 次）", attempt)
            log.warning("自动核验三次均失败，转人工扫码")

'''
s = s[:start] + new_block + s[end:]

# 人工等待阶段：只打一次提示，别每 15 秒刷
s = re.sub(r'\n            ticks \+= 1\n            if ticks % 3 == 0:.*?time\.sleep\(5\)',
           '\n            time.sleep(5)', s, flags=re.S)

BR.write_text(s, encoding="utf-8")
print("browser.py 人脸日志简化 + 3 次重试")

# ================= 2) tasks.py：403 记住，后续直接浏览器 =================
s = TK.read_text(encoding="utf-8")

if "_API_BLOCKED" not in s:
    s = s.replace("log = getLogger(__name__)",
                  "log = getLogger(__name__)\n\n_API_BLOCKED: set[str] = set()   # 这些课程的任务点接口上报被拒，直接走浏览器", 1)
    if "_API_BLOCKED" not in s:      # 兜底：找个模块级位置插
        s = s.replace("from .errors import", "_API_BLOCKED: set[str] = set()\n\nfrom .errors import", 1)

old_loop = '''    engine = (cfg.video.engine or "").strip().lower()
    if engine in ("api", "http", "auto"):'''
new_loop = '''    engine = (cfg.video.engine or "").strip().lower()
    if course.key in _API_BLOCKED and engine == "auto":
        log.info("该课程接口上报被平台拒绝，直接浏览器真播: %s", job.title[:26])
        engine = "browser"
    if engine in ("api", "http", "auto"):'''
assert old_loop in s
s = s.replace(old_loop, new_loop, 1)

old_403 = '''                if "403" in msg or "E1003" in msg:
                    log.warning("该视频接口上报被拒（403），直接改用浏览器真播：%s", job.title[:26])
                    break'''
new_403 = '''                if "403" in msg or "E1003" in msg:
                    _API_BLOCKED.add(course.key)     # 本课程后续都别再试接口
                    log.warning("接口上报被拒（403），改用浏览器真播：%s", job.title[:26])
                    break'''
if old_403 in s:
    s = s.replace(old_403, new_403, 1)

TK.write_text(s, encoding="utf-8")
print("tasks.py 403 记忆 + 跳过")
