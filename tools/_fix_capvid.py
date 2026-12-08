import pathlib

CAP = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")

# ---------- 1) OCR 不可用时：立刻转人工，不再空转 8 轮 ----------
s = CAP.read_text(encoding="utf-8")
old = '''        log.info("验证码[%d/%d] 识别中（图 %d KB）…", rnd, max_auto, max(1, len(img) // 1024))
        code = recognize(img)
        log.info("验证码识别结果: %s", code or "空")'''
new = '''        log.info("验证码[%d/%d] 识别中（图 %d KB）…", rnd, max_auto, max(1, len(img) // 1024))
        code = recognize(img)
        if code:
            log.info("验证码识别结果: %s", code)
        elif _ocr_broken:
            log.warning("OCR 不可用，跳过自动识别，直接转人工输入")
            break
        else:
            log.info("验证码识别失败（第 %d/%d 次）", rnd, max_auto)'''
assert old in s, "captcha loop anchor"
s = s.replace(old, new, 1)
CAP.write_text(s, encoding="utf-8")
print("captcha: OCR 不可用即转人工")

# ---------- 2) 播放停滞：只在有真实时长时干预，并降低日志频率 ----------
s = BR.read_text(encoding="utf-8")
old2 = '''                _sig = (vids[0].get("d", 0), vids[0].get("t", 0)) if vids else None
                # 空页/无 video 的自愈：连续几轮都拿不到视频就主动救一下
                if not vids:'''
new2 = '''                _sig = (vids[0].get("d", 0), vids[0].get("t", 0)) if vids else None
                # 只认"有真实时长"的播放器；页面里的广告/占位 video 不算
                _real = [v for v in (vids or []) if float(v.get("d") or 0) > 0]
                if vids and not _real:
                    self._no_dur = getattr(self, "_no_dur", 0) + 1
                    if self._no_dur in (5, 15, 30):
                        log.info("页面有 %d 个 video 但都没有时长，等待播放器初始化…",
                                 len(vids))
                    time.sleep(0.5)
                    continue
                self._no_dur = 0
                # 空页/无 video 的自愈：连续几轮都拿不到视频就主动救一下
                if not vids:'''
assert old2 in s, "stall anchor"
s = s.replace(old2, new2, 1)

# 停滞日志降噪
s = s.replace('''                    if self._stall >= 3 and self._stall % 3 == 0:
                        log.info("播放停滞，尝试强制恢复")
                        self.force_play()''',
'''                    if self._stall >= 3 and self._stall % 6 == 0:
                        log.info("播放停滞（%d 轮），尝试强制恢复", self._stall)
                        self.force_play()''', 1)
BR.write_text(s, encoding="utf-8")
print("browser: 只认真实播放器 + 降噪")
