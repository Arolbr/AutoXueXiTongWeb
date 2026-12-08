import pathlib
import re

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) JS_FACE_STATE：带上可见性/暂停/当前时间，才不会被"遮罩后面的隐藏 video"骗到
new_state = '''JS_FACE_STATE = r"""(() => {
  let visible = 0, paused = -1, t = 0, dur = 0, hasVideo = 0;
  function walk(doc, depth) {
    if (depth > 4) return;
    try {
      for (const v of doc.querySelectorAll('video')) {
        hasVideo++;
        const r = v.getBoundingClientRect();
        const vis = !!(v.offsetParent !== null && r.width > 50 && r.height > 50);
        if (vis) {
          visible++;
          if (v.paused) paused = 1; else if (paused !== 0) paused = 0;
          t = Math.max(t, Number(v.currentTime || 0));
          dur = Math.max(dur, isFinite(v.duration) ? Number(v.duration || 0) : 0);
        }
      }
      doc.querySelectorAll('iframe').forEach(f => {
        try { if (f.contentDocument) walk(f.contentDocument, depth + 1); } catch (e) {}
      });
    } catch (e) {}
  }
  walk(document, 0);
  const mask = document.querySelector('.chapterVideoFaceMaskDiv, [class*="faceMask"]');
  return JSON.stringify({hasVideo: hasVideo, visible: visible, paused: paused,
                         t: t, dur: dur, hasMask: !!mask});
})()"""'''

s = re.sub(r'JS_FACE_STATE = r"""\(\(\) => \{.*?\}\)\("""', new_state, s, count=1, flags=re.S)
if "visible: visible" not in s:
    raise SystemExit("JS_FACE_STATE 替换失败")

# 2) _face_passed：必须"可见 + 正在播放 + 有进度"，或遮罩消失
old = '''    def _face_passed(self) -> bool:
        """核验是否已经过了：遮罩消失 或 已回到播放页（video 且时长>0）。"""
        try:
            if not self.page_face_required():
                return True
        except Exception:  # noqa: BLE001
            return True
        try:
            raw = self._eval(JS_FACE_STATE, 6)
            st = json.loads(raw) if raw else {}
            if st.get("hasVideo") and float(st.get("dur") or 0) > 0:
                return True
        except Exception:  # noqa: BLE001
            pass
        return False'''
new = '''    def _face_passed(self) -> bool:
        """核验通过 = 遮罩消失，或"可见的 video 真的在播且已有进度"。

        注意：人脸页遮罩后面往往还藏着一个 video，光看 "有 video" 会误判成功。
        """
        try:
            if not self.page_face_required():
                return True
        except Exception:  # noqa: BLE001
            pass
        try:
            raw = self._eval(JS_FACE_STATE, 6)
            st = json.loads(raw) if raw else {}
            if st.get("visible", 0) < 1:
                return False            # 没有可见播放器 = 还在核验页
            if st.get("paused") == 0 and float(st.get("t") or 0) > 0.5:
                return True             # 真的在播了
        except Exception:  # noqa: BLE001
            pass
        return False'''
assert old in s, "_face_passed anchor missing"
s = s.replace(old, new, 1)

p.write_text(s, encoding="utf-8")
print("人脸判定收紧：必须可见且在播")
