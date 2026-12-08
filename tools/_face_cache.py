import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) face_cfg 提前定义（修 NameError）
s = s.replace('''        # ---- 优先：接口直接提交人脸（比假摄像头稳定，不依赖页面 DOM） ----
        hook = getattr(self, "face_hook", None)''',
'''        face_cfg = getattr(self.cfg, "face", None)

        # ---- 本轮已经核验过：直接重载页面确认，不再重复提交 ----
        global FACE_LAST_OK
        if FACE_LAST_OK and (time.time() - FACE_LAST_OK < 600):
            log.info("本轮已通过核验（%.0f 秒前），直接重载页面确认",
                     time.time() - FACE_LAST_OK)
            try:
                self._navigate(getattr(self, "_last_url", "") or "")
                time.sleep(3)
            except Exception:  # noqa: BLE001
                pass
            if self._face_passed():
                return True

        # ---- 优先：接口直接提交人脸（比假摄像头稳定，不依赖页面 DOM） ----
        hook = getattr(self, "face_hook", None)''', 1)

# 2) 去掉后面重复的 face_cfg 定义
s = s.replace('''        # ---- 自动核验：最多试 3 次，失败才转人工扫码 ----
        face_cfg = getattr(self.cfg, "face", None)
        y4m =''', '''        # ---- 自动核验：最多试 3 次，失败才转人工扫码 ----
        y4m =''', 1)

# 3) 提交成功后记时间戳
s = s.replace('''                if ok:
                    log.info("人脸接口提交成功，重新加载页面确认…")''',
'''                if ok:
                    FACE_LAST_OK = time.time()
                    log.info("人脸接口提交成功，重新加载页面确认…")''', 1)

# 4) 模块级变量
if "FACE_LAST_OK" not in s.split("class VideoPlayer")[0]:
    s = s.replace("FACE_LOCK = threading.Lock()   # 人脸核验串行：一次只处理一个泳道",
                  "FACE_LOCK = threading.Lock()   # 人脸核验串行：一次只处理一个泳道\n"
                  "FACE_LAST_OK = 0.0             # 本轮最近一次核验通过的时间戳", 1)

p.write_text(s, encoding="utf-8")
print("browser: face_cfg 修复 + 核验结果跨泳道复用")
