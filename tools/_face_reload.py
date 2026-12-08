import pathlib
import re

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
FA = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")

# ---------- 1) faceapi：缓存 objectId，别每次都上传 1MB ----------
s = FA.read_text(encoding="utf-8")
if "_OBJECT_ID" not in s:
    s = s.replace("_COOLDOWN_UNTIL = 0.0", "_OBJECT_ID = \"\"          # 复用已上传的照片，避免重复上传\n_OBJECT_TIME = 0.0\n_COOLDOWN_UNTIL = 0.0", 1)
    s = s.replace('''    data = _jitter_jpeg(Path(jpg_path))
    if not data:
        return False''',
'''    # 同一张照片 10 分钟内复用 objectId
    import time as _t0
    global _OBJECT_ID, _OBJECT_TIME
    object_id = _OBJECT_ID if (_t0.time() - _OBJECT_TIME < 600) else ""
    data = None if object_id else _jitter_jpeg(Path(jpg_path))
    if not object_id and not data:
        return False''', 1)
    s = s.replace('''    try:
        log.info("人脸: 上传照片（%d KB）…", max(1, len(data) // 1024))''',
'''    try:
        if not object_id:
            log.info("人脸: 上传照片（%d KB）…", max(1, len(data) // 1024))''', 1)
    s = s.replace('''        js = r.json() or {}
        object_id = js.get("objectId")
        if not object_id:''',
'''        js = r.json() or {}
        object_id = js.get("objectId") or object_id
        if not object_id:''', 1)
    s = s.replace('''        log.info("人脸上传成功 objectId=%s", object_id)''',
'''        _OBJECT_ID, _OBJECT_TIME = object_id, _t0.time()
        log.info("人脸上传成功 objectId=%s", object_id)''', 1)
    s = s.replace('''    try:
        r = session.post(
            API_UPLOAD,''',
'''    try:
        if object_id:
            r = None
        else:
            r = session.post(
                API_UPLOAD,''', 1)
    FA.write_text(s, encoding="utf-8")
    print("faceapi: objectId 复用")

# ---------- 2) browser：提交成功后必须重新加载页面，否则遮罩还在 ----------
s = BR.read_text(encoding="utf-8")

old = '''        hook = getattr(self, "face_hook", None)
        if hook is not None:
            log.info("检测到人脸，尝试接口提交…")'''
new = '''        hook = getattr(self, "face_hook", None)
        if hook is not None:
            log.info("检测到人脸，尝试接口提交…")'''
s = s.replace(old, new, 1)

# 在 hook 成功后插入"重新加载页面"再判定
old2 = '''                if ok:
                    log.info("人脸接口提交成功")
                    return True'''
new2 = '''                if ok:
                    log.info("人脸接口提交成功，重新加载页面确认…")
                    try:
                        self._navigate(getattr(self, "_last_url", "") or "")
                        time.sleep(3)
                    except Exception:  # noqa: BLE001
                        pass
                    if self._face_passed():
                        log.info("核验已解除，继续播放")
                        return True
                    log.warning("提交成功但页面仍在核验页，稍后重试")
                    time.sleep(getattr(face_cfg, "retry_seconds", 8) if face_cfg else 8)'''
assert old2 in s, "hook success anchor"
s = s.replace(old2, new2, 1)

# 只在"真的要人工"时打那句提示（避免每次循环都刷 + 触发弹窗）
s = s.replace('''                    log.warning("检测到人脸核验：请在手机学习通 App 完成核验，完成后会自动继续…")''',
'''                    log.warning("核验需要人工：请在手机学习通 App 完成（或扫码），完成后自动继续")''', 1)

BR.write_text(s, encoding="utf-8")
print("browser: 提交后重载页面再判定")
