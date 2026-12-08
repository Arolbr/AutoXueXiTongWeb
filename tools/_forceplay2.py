import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) 新脚本：取可见 video 的中心坐标（用于真实鼠标点击）
JS_RECT = r'''JS_VIDEO_RECT = r"""(() => {
  let best = null;
  function walk(doc, depth) {
    if (depth > 4 || best) return;
    try {
      for (const v of doc.querySelectorAll('video')) {
        const r = v.getBoundingClientRect();
        if (v.offsetParent !== null && r.width > 50 && r.height > 50) {
          best = {x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2)};
          return;
        }
      }
      doc.querySelectorAll('iframe').forEach(f => {
        try { if (f.contentDocument) walk(f.contentDocument, depth + 1); } catch (e) {}
      });
    } catch (e) {}
  }
  walk(document, 0);
  return best ? JSON.stringify(best) : '';
})()"""'''

if "JS_VIDEO_RECT" not in s:
    s = s.replace('JS_FORCE_PLAY = r"""', JS_RECT + '\n\nJS_FORCE_PLAY = r"""', 1)

# 2) 新增 force_play()：JS 播放 -> 不行就真实点击一次
if "def force_play(" not in s:
    s = s.replace("    def _face_passed(self) -> bool:",
'''    def force_play(self) -> str:
        """强制播放：先 JS play()，仍没播就发一次真实鼠标点击（绕过 autoplay 限制）。"""
        info = ""
        try:
            info = self._eval(JS_FORCE_PLAY, 12) or ""
            log.info("恢复播放(JS): %s", info)
        except Exception as exc:  # noqa: BLE001
            log.warning("恢复播放(JS) 失败: %s", exc)
        try:
            st = json.loads(info) if info else {}
        except ValueError:
            st = {}
        if st.get("playing", 0) >= 1:
            return info

        # JS 没播起来：用 CDP 发真实点击
        try:
            raw = self._eval(JS_VIDEO_RECT, 8)
            rect = json.loads(raw) if raw else None
        except Exception:  # noqa: BLE001
            rect = None
        if rect:
            for kind in ("mousePressed", "mouseReleased"):
                try:
                    self._send("Input.dispatchMouseEvent", {
                        "type": kind, "x": rect["x"], "y": rect["y"],
                        "button": "left", "clickCount": 1
                    })
                except Exception:  # noqa: BLE001
                    pass
            time.sleep(1.2)
            try:
                info2 = self._eval(JS_FORCE_PLAY, 12) or ""
                log.info("恢复播放(点击后): %s", info2)
                return info2
            except Exception:  # noqa: BLE001
                pass
        else:
            log.warning("没找到可见播放器区域，无法点击")
        return info

    def _face_passed(self) -> bool:''', 1)

# 3) 人脸通过后改用 force_play()
s = s.replace('''                        # 核验通过后播放器常处于"暂停 + 0 秒"，这里强制 play 一次
                        try:
                            st = self._eval(JS_FORCE_PLAY, 8)
                            log.info("恢复播放: %s", st)
                        except Exception:  # noqa: BLE001
                            pass''',
'''                        # 核验通过后播放器常处于"暂停 + 0 秒"：JS 播放 + 真实点击兜底
                        self.force_play()''', 1)

# 4) 停滞时也用 force_play
s = s.replace('''                    if self._stall >= 3 and self._stall % 3 == 0:
                        try:
                            self._eval(JS_FORCE_PLAY, 8)
                            log.info("播放停滞，已强制恢复")
                        except Exception:  # noqa: BLE001
                            pass''',
'''                    if self._stall >= 3 and self._stall % 3 == 0:
                        log.info("播放停滞，尝试强制恢复")
                        self.force_play()''', 1)

p.write_text(s, encoding="utf-8")
print("browser.py 加 force_play（JS + 真实点击）")
