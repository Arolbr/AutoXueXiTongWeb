import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
s = p.read_text(encoding="utf-8")

# 在 _engine 之前插入 RapidOCR 引擎
if "RapidOCR" not in s:
    block = '''_rapid: Any = None
_rapid_broken = False


def _rapid_engine(timeout: float = 30.0):
    """优先用 RapidOCR（对线程环境更稳），没装就返回 None。"""
    global _rapid, _rapid_broken
    if _rapid is not None:
        return _rapid
    if _rapid_broken:
        return None

    import threading as _th

    if _th.current_thread() is _th.main_thread():
        try:
            from rapidocr_onnxruntime import RapidOCR

            _rapid = RapidOCR()
            log.info("验证码: RapidOCR 已就绪")
            return _rapid
        except Exception as exc:  # noqa: BLE001
            _rapid_broken = True
            log.info("RapidOCR 不可用（%s），试 ddddocr", exc)
            return None

    box: dict = {}
    done = _th.Event()

    def _init() -> None:
        try:
            from rapidocr_onnxruntime import RapidOCR

            box["eng"] = RapidOCR()
        except Exception as exc:  # noqa: BLE001
            box["err"] = exc
        finally:
            done.set()

    _th.Thread(target=_init, daemon=True).start()
    if not done.wait(timeout):
        _rapid_broken = True
        log.info("RapidOCR 初始化超时（>%ds），试 ddddocr", int(timeout))
        return None
    if "err" in box:
        _rapid_broken = True
        log.info("RapidOCR 初始化失败（%s），试 ddddocr", box["err"])
        return None
    _rapid = box["eng"]
    log.info("验证码: RapidOCR 已就绪")
    return _rapid


'''
    s = s.replace("_ocr_broken = False", block + "_ocr_broken = False", 1)

# recognize：先 RapidOCR，再 ddddocr
old = '''def recognize(img_bytes: bytes, tries: int = 2, timeout: float = 12.0) -> str:
    """识别验证码，失败/超时返回空串。"""
    eng = _engine()
    if eng is None:
        return "" '''
new = '''def recognize(img_bytes: bytes, tries: int = 2, timeout: float = 20.0) -> str:
    """识别验证码：RapidOCR 优先，失败再退 ddddocr。"""
    rap = _rapid_engine()
    if rap is not None:
        try:
            res = rap(img_bytes)
            texts = ""
            if isinstance(res, tuple):        # (result, elapse)
                items = res[0] or []
                texts = "".join(str(it[1]) for it in items if len(it) > 1)
            elif isinstance(res, list):
                texts = "".join(str(it[1]) for it in res if len(it) > 1)
            code = _normalize_code(texts)
            if len(code) >= 4:
                return code
            log.debug("RapidOCR 结果不足: %r", texts)
        except Exception as exc:  # noqa: BLE001
            log.debug("RapidOCR 识别异常: %s", exc)

    eng = _engine()
    if eng is None:
        return "" '''
assert old in s, "recognize head anchor"
s = s.replace(old, new, 1)

p.write_text(s, encoding="utf-8")
print("captcha: RapidOCR 优先")
