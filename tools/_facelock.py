import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) 全局人脸锁：同一时间只允许一个泳道处理人脸，避免互相抢标签页/抢遮罩
if "FACE_LOCK" not in s:
    s = s.replace("FACE_PLAYER = None",
                  "FACE_PLAYER = None\nFACE_LOCK = threading.Lock()   # 人脸核验串行：一次只处理一个泳道", 1)

old = '''        global FACE_PLAYER
        FACE_PLAYER = self          # 记住是哪张标签页需要人脸，桥接层优先截它'''
new = '''        global FACE_PLAYER
        label = getattr(self, "label", "?")
        # 串行化：别的泳道正在做人脸时，这里排队等，避免同时操作同一个 Chrome
        log.info("核验[%s] 等待人脸锁…", label)
        with FACE_LOCK:
            log.info("核验[%s] 开始处理", label)
            FACE_PLAYER = self          # 记住是哪张标签页需要人脸，桥接层优先截它
            try:
                return self._wait_face_clear_locked(minutes)
            finally:
                log.info("核验[%s] 处理结束", label)

    def _wait_face_clear_locked(self, minutes: int) -> bool:
        global FACE_PLAYER
        FACE_PLAYER = self'''
assert old in s, "anchor missing"
s = s.replace(old, new, 1)
p.write_text(s, encoding="utf-8")
print("browser.py 人脸串行锁")
