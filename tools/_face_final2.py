import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
BRIDGE = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")

# ---------- 1) 顺序调整：接口要求 App → 先试 H5 → 再扫码 ----------
s = BR.read_text(encoding="utf-8")
s = s.replace('''                    if "app" in (_fa.LAST_REASON or "").lower():
                        log.warning("该课程要求 App 实人认证，直接转人工扫码")
                        return self._wait_human_scan(minutes)''',
'''                    if "app" in (_fa.LAST_REASON or "").lower():
                        log.warning("该课程要求 App 实人认证，先试移动端 H5")
                        if getattr(face_cfg, "h5_mobile", True) and self._try_h5_face():
                            return True
                        log.warning("H5 也不行，转人工扫码")
                        return self._wait_human_scan(minutes)''', 1)
BR.write_text(s, encoding="utf-8")
print("browser: App → H5 → 扫码 的顺序")

# ---------- 2) 只截人脸/二维码区域 ----------
JS_RECT = '''
JS_FACE_REGION = r"""(() => {
  const sels = ['.chapterVideoFaceMaskDiv', '[class*="faceMask"]', '[class*="qrcode"]',
                '[class*="QRCode"]', '[id*="qrcode"]', 'canvas'];
  function walk(doc, depth) {
    if (depth > 4) return null;
    try {
      for (const sel of sels) {
        for (const el of doc.querySelectorAll(sel)) {
          const r = el.getBoundingClientRect();
          if (el.offsetParent !== null && r.width > 120 && r.height > 120) {
            return {x: Math.max(0, r.left), y: Math.max(0, r.top),
                    width: Math.min(r.width, 900), height: Math.min(r.height, 900)};
          }
        }
      }
      for (const f of doc.querySelectorAll('iframe')) {
        try { if (f.contentDocument) { const r2 = walk(f.contentDocument, depth + 1); if (r2) return r2; } } catch (e) {}
      }
    } catch (e) {}
    return null;
  }
  const r = walk(document, 0);
  return r ? JSON.stringify(r) : '';
})()"""
'''

s = BR.read_text(encoding="utf-8")
if "JS_FACE_REGION" not in s:
    s = s.replace("JS_FACE_STATE = ", JS_RECT.strip() + "\n\nJS_FACE_STATE = ", 1)

if "def face_screenshot" not in s:
    s = s.replace("    def _wait_human_scan(self, minutes: int) -> bool:",
'''    def face_screenshot(self) -> str:
        """只截人脸/二维码区域；找不到就回退整页。"""
        try:
            raw = self._eval(JS_FACE_REGION, 8)
            if raw:
                rect = json.loads(raw)
                params = {"format": "png", "fromSurface": True, "clip": {
                    "x": rect["x"], "y": rect["y"],
                    "width": rect["width"], "height": rect["height"], "scale": 2}}
                r = self._call("Page.captureScreenshot", params, 15)
                data = (r.get("result") or {}).get("data") or ""
                if data:
                    log.info("人脸截图：已裁剪到 %.0fx%.0f 区域", rect["width"], rect["height"])
                    return data
        except Exception as exc:  # noqa: BLE001
            log.debug("裁剪截图失败: %s", exc)
        return self.screenshot_page()

    def _wait_human_scan(self, minutes: int) -> bool:''', 1)
BR.write_text(s, encoding="utf-8")
print("browser: face_screenshot 裁剪")

# ---------- 3) bridge 优先用裁剪截图 ----------
s = BRIDGE.read_text(encoding="utf-8")
s = s.replace('''                        if player is not None:
                            shot = player.screenshot_page()''',
'''                        if player is not None:
                            shot = (player.face_screenshot()
                                    if hasattr(player, "face_screenshot")
                                    else player.screenshot_page())''', 1)
BRIDGE.write_text(s, encoding="utf-8")
print("bridge: 优先裁剪截图")
