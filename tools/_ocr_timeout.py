import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
s = p.read_text(encoding="utf-8")

start = s.index("def _engine():")
end = s.index("def recognize(", start)

NEW = '''_ocr_broken = False


def _engine(timeout: float = 20.0):
    """加载 ddddocr。首次初始化可能很慢甚至卡死，这里加超时保护。"""
    global _ocr, _ocr_broken
    if _ocr is not None:
        return _ocr
    if _ocr_broken:
        return None

    import threading as _th

    box: dict = {}
    done = _th.Event()

    def _init() -> None:
        try:
            import ddddocr

            box["eng"] = ddddocr.DdddOcr(show_ad=False)
        except Exception as exc:  # noqa: BLE001
            box["err"] = exc
        finally:
            done.set()

    log.info("验证码: 正在加载 ddddocr（最多等 %d 秒）…", int(timeout))
    _t = _th.Thread(target=_init, daemon=True)
    _t.start()
    if not done.wait(timeout):
        _ocr_broken = True
        log.error("ddddocr 初始化超时（>%ds），本次改为纯人工输入", int(timeout))
        return None
    if "err" in box:
        _ocr_broken = True
        log.error("ddddocr 初始化失败: %s", box["err"])
        return None
    _ocr = box["eng"]
    log.info("验证码: ddddocr 已就绪")
    return _ocr


'''
s = s[:start] + NEW + s[end:]

# recognize：超时保护
old_rec = '''def recognize(img_bytes: bytes, tries: int = 2) -> str:
    """识别验证码，失败返回空串。"""
    eng = _engine()
    for i in range(tries):
        try:
            txt = eng.classification(img_bytes) or ""'''
new_rec = '''def recognize(img_bytes: bytes, tries: int = 2, timeout: float = 12.0) -> str:
    """识别验证码，失败/超时返回空串。"""
    eng = _engine()
    if eng is None:
        return ""

    import threading as _th

    for i in range(tries):
        box: dict = {}
        done = _th.Event()

        def _run() -> None:
            try:
                box["txt"] = eng.classification(img_bytes) or ""
            except Exception as exc:  # noqa: BLE001
                box["err"] = exc
            finally:
                done.set()

        _th.Thread(target=_run, daemon=True).start()
        if not done.wait(timeout):
            log.warning("验证码识别超时（>%ds）", int(timeout))
            return ""
        if "err" in box:
            log.debug("ddddocr 异常: %s", box["err"])
        txt = box.get("txt", "")'''
assert old_rec in s, "recognize anchor missing"
s = s.replace(old_rec, new_rec, 1)

p.write_text(s, encoding="utf-8")
print("captcha: ddddocr 加载/识别都加超时")
