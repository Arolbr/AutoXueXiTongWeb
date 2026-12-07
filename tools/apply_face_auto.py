import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
BRIDGE = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")

# ---------------- 1) 人脸：自动优先，人工兜底 ----------------
s = BR.read_text(encoding="utf-8")

old = '''        deadline = time.time() + minutes * 60
        ticks = 0
        global FACE_PLAYER
        FACE_PLAYER = self          # 记住是哪张标签页需要人脸，桥接层优先截它
        while time.time() < deadline:'''

new = '''        global FACE_PLAYER
        FACE_PLAYER = self          # 记住是哪张标签页需要人脸，桥接层优先截它

        # ---- 优先自动：假摄像头 + 自动点"开始验证" ----
        face_cfg = getattr(self.cfg, "face", None)
        y4m = os.environ.get("SUPERSTAR_FACE_Y4M") or (getattr(face_cfg, "y4m", "") or "")
        if y4m and Path(y4m).exists() and getattr(face_cfg, "auto_click", True):
            log.info("核验自动化：点击开始验证，等待通过…")
            try:
                clicked = self._eval(JS_FACE_CONFIRM, 8)
                log.info("核验自动化：已点击 %s 个按钮", clicked)
            except Exception as exc:  # noqa: BLE001
                log.debug("自动点击失败: %s", exc)
            auto_deadline = time.time() + int(getattr(face_cfg, "wait_seconds", 45) or 45)
            while time.time() < auto_deadline:
                time.sleep(2)
                try:
                    if not self.page_face_required():
                        log.info("核验自动化：已通过")
                        return True
                except Exception:  # noqa: BLE001
                    return True
            log.warning("核验自动通过超时，转人工（请用手机学习通完成）")

        deadline = time.time() + minutes * 60
        ticks = 0
        while time.time() < deadline:'''

assert old in s, "anchor missing"
s = s.replace(old, new, 1)

# 人工等待的提示语保留"手机"字样，方便桥接层截图
if "请在手机学习通完成核验" not in s:
    s = s.replace('log.warning("检测到人脸核验：请在手机学习通 App 完成人脸，完成后会自动继续…")',
                  'log.warning("检测到人脸核验：请在手机学习通 App 完成核验，完成后会自动继续…")', 1)

BR.write_text(s, encoding="utf-8")
print("browser.py 人脸自动化优先")

# ---------------- 2) 桥接层：只在真正需要人时截图 ----------------
s = BRIDGE.read_text(encoding="utf-8")
if '"手机"' not in s:
    s = s.replace('if "人脸" in msg or "扫码" in msg:',
                  'if ("扫码" in msg) or ("核验" in msg and "手机" in msg) or ("人脸" in msg and "手机" in msg):', 1)
    BRIDGE.write_text(s, encoding="utf-8")
    print("bridge.py 截图触发条件收紧")
