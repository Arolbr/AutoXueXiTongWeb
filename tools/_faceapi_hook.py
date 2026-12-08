import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
TK = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")

# ---------------- 1) browser：加 face_hook（接口提交优先于假摄像头） ----------------
s = BR.read_text(encoding="utf-8")

if "self.face_hook" not in s:
    s = s.replace("        self._mid = 0", "        self._mid = 0\n        self.face_hook = None   # 由 tasks 注入：用接口提交人脸", 1)
    if "self.face_hook" not in s:      # 兜底：放到 __init__ 末尾附近
        s = s.replace("    def _face_passed(self) -> bool:",
'''    face_hook = None      # 由 tasks 注入：() -> bool，成功返回 True

    def _face_passed(self) -> bool:''', 1)

old = '''        # ---- 自动核验：最多试 3 次，失败才转人工扫码 ----'''
new = '''        # ---- 优先：接口直接提交人脸（移植自 CxKitty，比假摄像头可靠） ----
        hook = getattr(self, "face_hook", None)
        if hook is not None:
            try:
                log.info("检测到人脸，尝试接口提交…")
                if hook():
                    log.info("人脸接口提交成功")
                    return True
                log.warning("人脸接口提交未通过，改用假摄像头")
            except Exception as exc:  # noqa: BLE001
                log.warning("人脸接口提交异常: %s", exc)

        # ---- 自动核验：最多试 3 次，失败才转人工扫码 ----'''
assert old in s
s = s.replace(old, new, 1)
BR.write_text(s, encoding="utf-8")
print("browser.py face_hook 就绪")

# ---------------- 2) tasks：注入 hook ----------------
s = TK.read_text(encoding="utf-8")
if "faceapi" not in s:
    s = s.replace("from .errors import", "from . import faceapi\nfrom .errors import", 1)

    old2 = '''            player = player or get_player(cfg, api)'''
    new2 = '''            player = player or get_player(cfg, api)
            if player is not None and getattr(player, "face_hook", None) is None:
                _p = Path(os.environ.get("SUPERSTAR_FACE_JPG", "") or
                          (getattr(cfg.face, "jpg", "") or "")) if "os" in globals() else None
                def _face_hook(_api=api, _course=course, _chapter=chapter, _job=job):
                    import os as _os
                    from pathlib import Path as _P
                    jpg = _os.environ.get("SUPERSTAR_FACE_JPG", "") or (getattr(cfg.face, "jpg", "") or "")
                    if not jpg or not _P(jpg).exists():
                        return False
                    return faceapi.submit(_api, jpg, {
                        "courseId": _course.course_id,
                        "clazzId": _course.clazz_id,
                        "cpi": getattr(_course, "cpi", ""),
                        "chapterId": _chapter.knowledge_id,
                        "objectId": _job.object_id,
                    })
                player.face_hook = _face_hook'''
    assert old2 in s, "player anchor missing"
    s = s.replace(old2, new2, 1)
    TK.write_text(s, encoding="utf-8")
    print("tasks.py 注入 face_hook")
