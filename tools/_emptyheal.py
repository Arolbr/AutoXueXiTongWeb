import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) 加载循环里：vids 为空也要自愈（提示 + 强制播放 + 必要时重新导航）
old = '''                _sig = (vids[0].get("d", 0), vids[0].get("t", 0)) if vids else None'''
new = '''                _sig = (vids[0].get("d", 0), vids[0].get("t", 0)) if vids else None
                # 空页/无 video 的自愈：连续几轮都拿不到视频就主动救一下
                if not vids:
                    self._empty = getattr(self, "_empty", 0) + 1
                    if self._empty in (4, 10, 18):
                        log.info("第 %d 轮仍没有 video，尝试恢复播放", self._empty)
                        self.force_play()
                    if self._empty == 24:
                        try:
                            log.info("仍未出现 video，重新打开本章页面")
                            self._navigate(getattr(self, "_last_url", "") or "")
                            time.sleep(3)
                        except Exception:  # noqa: BLE001
                            pass
                else:
                    self._empty = 0'''
assert old in s, "loop anchor missing"
s = s.replace(old, new, 1)

p.write_text(s, encoding="utf-8")
print("browser.py 加空页自愈")
