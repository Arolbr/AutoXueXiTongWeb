import pathlib

CFG = pathlib.Path(r"R:\SuperStar\superstar\config.py")
BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")

# 1) 配置开关
s = CFG.read_text(encoding="utf-8")
if "h5_mobile" not in s:
    s = s.replace('    auto_click: bool = True       # 自动点"开始验证/同意"这类按钮',
                  '    auto_click: bool = True       # 自动点"开始验证/同意"这类按钮\n'
                  '    h5_mobile: bool = True        # 人脸页优先试移动端 H5（网页摄像头采集）', 1)
    CFG.write_text(s, encoding="utf-8")
    print("config: face.h5_mobile")

# 2) browser：H5 尝试
s = BR.read_text(encoding="utf-8")

METHOD = '''    def _try_h5_face(self) -> bool:
        """用移动端 UA 重开本章，让人脸页走 H5 摄像头采集（假摄像头喂帧）。"""
        url = getattr(self, "_last_url", "") or ""
        if not url:
            return False
        mobile_ua = ("Mozilla/5.0 (Linux; Android 13; MI 13) AppleWebKit/537.36 "
                     "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        try:
            self._send("Emulation.setUserAgentOverride", {
                "userAgent": mobile_ua, "platform": "Android",
                "acceptLanguage": "zh-CN,zh;q=0.9",
            })
            self._send("Emulation.setDeviceMetricsOverride", {
                "width": 412, "height": 915, "deviceScaleFactor": 2.6, "mobile": True,
            })
            log.info("人脸: 切换到移动端 UA，尝试 H5 摄像头核验")
            self._navigate(url)
            time.sleep(4)
            for _ in range(3):
                try:
                    self._eval(JS_FACE_CONFIRM, 8)
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(5)
                if self._face_passed():
                    log.info("人脸: H5 核验通过")
                    return True
                try:
                    txt = self._eval(
                        "document.body ? document.body.innerText.slice(0,300) : ''", 8) or ""
                    if "app" in txt.lower() and "人脸" in txt:
                        log.warning("人脸: H5 页面仍要求使用 App")
                        break
                except Exception:  # noqa: BLE001
                    pass
        except Exception as exc:  # noqa: BLE001
            log.debug("H5 人脸尝试失败: %s", exc)
        finally:
            try:
                self._send("Emulation.clearDeviceMetricsOverride", {})
            except Exception:  # noqa: BLE001
                pass
        return False

    def _face_passed(self) -> bool:'''

if "_try_h5_face" not in s:
    s = s.replace("    def _face_passed(self) -> bool:", METHOD, 1)
    print("browser: 加 _try_h5_face")

if "自动核验三次均失败，尝试移动端" not in s:
    s = s.replace('            log.warning("自动核验三次均失败，转人工扫码")',
'''            log.warning("自动核验三次均失败，尝试移动端 H5 摄像头核验")
            if getattr(face_cfg, "h5_mobile", True) and self._try_h5_face():
                return True
            log.warning("H5 也不行，转人工扫码")''', 1)
    print("browser: 失败后先试 H5")

BR.write_text(s, encoding="utf-8")
