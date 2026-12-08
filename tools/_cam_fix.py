import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

bad = '''                log.info("CDP 重连成功（附着已有标签页 %s）", (pages[0].get("url") or "")[:60])
            self._grant_camera()
                return'''
good = '''                log.info("CDP 重连成功（附着已有标签页 %s）", (pages[0].get("url") or "")[:60])
                self._grant_camera()
                return'''

if bad in s:
    s = s.replace(bad, good, 1)
    p.write_text(s, encoding="utf-8")
    print("缩进已修")
else:
    print("未找到锚点")
