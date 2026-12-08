import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
s = p.read_text(encoding="utf-8")

BLOCK = '''_rapid: Any = None
_rapid_broken = False


def _rapid_engine(timeout: float = 30.0):
    """优先用 RapidOCR（对线程环境更稳），没装就返回 None。"""
    global _rapid, _rapid_broken
    if _rapid is not None:
        return _rapid
    if _rapid_broken:
        return None
    try:
        from rapidocr_onnxruntime import RapidOCR
    except Exception as exc:  # noqa: BLE001
        _rapid_broken = True
        log.info("RapidOCR 未安装（%s），改用 ddddocr", exc)
        return None

    import threading as _th

    box: dict = {}
    done = _th.Event()

    def _init() -> None:
        try:
            box["eng"] = RapidOCR()
        except Exception as exc:  # noqa: BLE001
            box["err"] = exc
        finally:
            done.set()

    _th.Thread(target=_init, daemon=True).start()
    if not done.wait(timeout):
        _rapid_broken = True
        log.info("RapidOCR 初始化超时（>%ds），改用 ddddocr", int(timeout))
        return None
    if "err" in box:
        _rapid_broken = True
        log.info("RapidOCR 初始化失败（%s），改用 ddddocr", box["err"])
        return None
    _rapid = box["eng"]
    log.info("验证码: RapidOCR 已就绪")
    return _rapid


'''

if "_rapid_engine" not in s:
    s = s.replace("_ocr_broken = False", BLOCK + "_ocr_broken = False", 1)

head_old = '''def recognize(img_bytes: bytes, tries: int = 2, timeout: float = 12.0) -> str:
    """识别验证码，失败/超时返回空串。"""
    eng = _engine()
    if eng is None:
        return ""'''
head_new = '''def recognize(img_bytes: bytes, tries: int = 2, timeout: float = 20.0) -> str:
    """识别验证码：RapidOCR 优先，失败再退 ddddocr。"""
    rap = _rapid_engine()
    if rap is not None:
        try:
            res = rap(img_bytes)
            items = res[0] if isinstance(res, tuple) else res
            texts = "".join(str(it[1]) for it in (items or []) if len(it) > 1)
            code = _normalize_code(texts)
            if len(code) >= 4:
                return code
            log.debug("RapidOCR 结果不足: %r", texts)
        except Exception as exc:  # noqa: BLE001
            log.debug("RapidOCR 识别异常: %s", exc)

    eng = _engine()
    if eng is None:
        return ""'''

if head_old in s:
    s = s.replace(head_old, head_new, 1)
    print("recognize 已改为 RapidOCR 优先")
else:
    print("!! recognize 头未命中")

p.write_text(s, encoding="utf-8")
print("写入完成，_rapid_engine 存在:", "_rapid_engine" in s)
