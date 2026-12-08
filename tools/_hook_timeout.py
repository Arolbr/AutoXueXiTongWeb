import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
FA = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")

# 1) 调用 hook 时加硬超时（45s），并且每步都有日志
s = BR.read_text(encoding="utf-8")
old = '''        hook = getattr(self, "face_hook", None)
        if hook is not None:
            try:
                log.info("检测到人脸，尝试接口提交…")
                if hook():
                    log.info("人脸接口提交成功")
                    return True
                log.warning("人脸接口提交未通过，改用假摄像头")
            except Exception as exc:  # noqa: BLE001
                log.warning("人脸接口提交异常: %s", exc)'''
new = '''        hook = getattr(self, "face_hook", None)
        if hook is not None:
            log.info("检测到人脸，尝试接口提交…")
            try:
                import concurrent.futures as _cf

                with _cf.ThreadPoolExecutor(max_workers=1) as _pool:
                    _fut = _pool.submit(hook)
                    try:
                        ok = bool(_fut.result(timeout=45))
                    except _cf.TimeoutError:
                        ok = False
                        log.warning("人脸接口提交超时（>45s），改用假摄像头")
                if ok:
                    log.info("人脸接口提交成功")
                    return True
                log.warning("人脸接口提交未通过，改用假摄像头")
            except Exception as exc:  # noqa: BLE001
                log.warning("人脸接口提交异常: %s", exc)'''
assert old in s, "hook anchor missing"
s = s.replace(old, new, 1)
BR.write_text(s, encoding="utf-8")
print("browser.py hook 加 45s 超时")

# 2) faceapi：每步先打日志再请求，超时更短
s = FA.read_text(encoding="utf-8")
s = s.replace('    try:\n        r = session.get(API_TOKEN, timeout=15)',
              '    try:\n        log.info("人脸: 取云盘 token…")\n        r = session.get(API_TOKEN, timeout=12)', 1)
s = s.replace('''    try:
        r = session.post(
            API_UPLOAD,''',
'''    try:
        log.info("人脸: 上传照片（%d KB）…", max(1, len(data) // 1024))
        r = session.post(
            API_UPLOAD,''', 1)
s = s.replace('            timeout=30,\n        )\n        js = r.json() or {}\n        object_id',
              '            timeout=25,\n        )\n        js = r.json() or {}\n        object_id', 1)
FA.write_text(s, encoding="utf-8")
print("faceapi 每步日志 + 更短超时")
