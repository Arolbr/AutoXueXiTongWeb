import pathlib

FA = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")
BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")

# ---------- 1) faceapi：记录最后一次失败原因 ----------
s = FA.read_text(encoding="utf-8")

if "LAST_REASON" not in s:
    s = s.replace('_OBJECT_ID = ""',
                  'LAST_REASON = ""           # 最近一次失败原因（上层据此判断是否必须用 App）\n'
                  '_OBJECT_ID = ""', 1)

    s = s.replace('''    ok = False
    try:
        r = session.get(API_SUBMIT_NEW''',
'''    ok = False
    last_msg = ""
    try:
        r = session.get(API_SUBMIT_NEW''', 1)

    s = s.replace('''        ok = bool(js.get("status"))
        log.info("人脸核验提交(新): status=%s msg=%s", js.get("status"), js.get("msg", ""))''',
'''        ok = bool(js.get("status"))
        last_msg = str(js.get("msg") or "")
        log.info("人脸核验提交(新): status=%s msg=%s", js.get("status"), last_msg)''', 1)

    s = s.replace('''            ok = bool(js.get("status"))
            log.info("人脸核验提交(旧): status=%s msg=%s", js.get("status"), js.get("msg", ""))''',
'''            ok = bool(js.get("status"))
            if not js.get("status"):
                last_msg = str(js.get("msg") or last_msg)
            log.info("人脸核验提交(旧): status=%s msg=%s", js.get("status"), js.get("msg", ""))''', 1)

    s = s.replace('''    if ok:
        globals()["_COOLDOWN_UNTIL"] = 0.0''',
'''    globals()["LAST_REASON"] = "" if ok else last_msg[:120]
    if ok:
        globals()["_COOLDOWN_UNTIL"] = 0.0''', 1)

    FA.write_text(s, encoding="utf-8")
    print("faceapi: 记录失败原因")

# ---------- 2) browser：必须 App → 直接转扫码 ----------
s = BR.read_text(encoding="utf-8")

if "必须 App 实人认证" not in s:
    s = s.replace('                log.warning("人脸接口提交未通过，改用假摄像头")',
'''                # 平台要求 App 实人认证：网页手段一律无效，直接转扫码
                try:
                    from . import faceapi as _fa

                    if "app" in (_fa.LAST_REASON or "").lower():
                        log.warning("该课程要求 App 实人认证，直接转人工扫码")
                        return self._wait_human_scan(minutes)
                except Exception:  # noqa: BLE001
                    pass
                log.warning("人脸接口提交未通过，改用假摄像头")''', 1)
    print("browser: 必须 App 时转扫码")

    s = s.replace("    def wait_face_clear(self, minutes: int = 10) -> bool:",
'''    def _wait_human_scan(self, minutes: int) -> bool:
        """人工兜底：提示扫码，等遮罩消失（桥接层会推送页面截图）。"""
        log.warning("核验需要人工：请在手机学习通 App 完成（或扫码），完成后自动继续")
        deadline = time.time() + minutes * 60
        while time.time() < deadline:
            time.sleep(5)
            if self._face_passed():
                log.info("人工核验完成")
                return True
        return False

    def wait_face_clear(self, minutes: int = 10) -> bool:''', 1)

BR.write_text(s, encoding="utf-8")
print("browser: 加 _wait_human_scan")
