import pathlib

CAP = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
BR = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")

# 1) 主线程里直接初始化（不套超时线程），避免 onnxruntime 在子线程里卡死
s = CAP.read_text(encoding="utf-8")
s = s.replace('''    import threading as _th

    box: dict = {}
    done = _th.Event()''',
'''    import threading as _th

    # 主线程里 onnxruntime 初始化很稳（实测 0.1s）；子线程里偶发死锁，所以主线程直连
    if _th.current_thread() is _th.main_thread():
        try:
            import ddddocr

            _ocr = ddddocr.DdddOcr(show_ad=False)
            log.info("验证码: ddddocr 已就绪（主线程直连）")
            return _ocr
        except Exception as exc:  # noqa: BLE001
            _ocr_broken = True
            log.error("ddddocr 初始化失败: %s", exc)
            return None

    box: dict = {}
    done = _th.Event()''', 1)
CAP.write_text(s, encoding="utf-8")
print("captcha: 主线程直连初始化")

# 2) bridge 启动时预热 OCR（在主线程，早于任何任务）
s = BR.read_text(encoding="utf-8")
if "OCR 预热" not in s:
    s = s.replace('    emit(type="hello", version=version_label())',
'''    # 预热 OCR：ddddocr 在子线程里初始化会偶发死锁，趁主线程先加载好
    try:
        from superstar import captcha as _cap

        _cap._engine(30)
        emit(type="log", level="INFO", code="", msg="OCR 预热完成")
    except Exception as _e:  # noqa: BLE001
        emit(type="log", level="WARN", code="", msg=f"OCR 预热失败（将转人工）: {_e}")

    emit(type="hello", version=version_label())''', 1)
    BR.write_text(s, encoding="utf-8")
    print("bridge: 启动时预热 OCR")
