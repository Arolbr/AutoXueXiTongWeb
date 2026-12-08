import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

# 1) 新增"强制播放"脚本：静音 + play() + 重试，穿透 iframe
JS = '''
JS_FORCE_PLAY = r"""(() => {
  const out = {found: 0, playing: 0, dur: 0, t: 0};
  function walk(doc, depth) {
    if (depth > 4) return;
    try {
      const vs = [...doc.querySelectorAll('video')];
      for (const v of vs) {
        out.found++;
        try {
          v.muted = true;                 // 静音才能保证自动播放不被拦
          v.autoplay = true;
          if (v.paused) { const p = v.play(); if (p && p.catch) p.catch(() => {}); }
          out.dur = Math.max(out.dur, Number(v.duration || 0));
          out.t = Math.max(out.t, Number(v.currentTime || 0));
          if (!v.paused) out.playing++;
        } catch (e) {}
      }
      doc.querySelectorAll('iframe').forEach(f => {
        try { if (f.contentDocument) walk(f.contentDocument, depth + 1); } catch (e) {}
      });
    } catch (e) {}
  }
  walk(document, 0);
  return JSON.stringify(out);
})()"""

'''
if "JS_FORCE_PLAY" not in s:
    s = s.replace("JS_FACE_STATE = ", JS.strip() + "\n\nJS_FACE_STATE = ", 1)

# 2) 人脸通过后：等待页面切换 + 强制播放
old = '''                    if self.wait_face_clear(minutes=10):
                        log.info("人脸核验已通过，继续加载视频")
                        t0 = time.time()          # 重新计时，别让人脸等待吃掉加载超时
                        continue'''
new = '''                    if self.wait_face_clear(minutes=10):
                        log.info("人脸核验已通过，继续加载视频")
                        time.sleep(2)
                        # 核验通过后播放器常处于"暂停 + 0 秒"，这里强制 play 一次
                        try:
                            st = self._eval(JS_FORCE_PLAY, 8)
                            log.info("恢复播放: %s", st)
                        except Exception:  # noqa: BLE001
                            pass
                        t0 = time.time()          # 重新计时，别让人脸等待吃掉加载超时
                        continue'''
assert old in s, "face-post anchor missing"
s = s.replace(old, new, 1)

# 3) 加载循环里：连续 6 轮没有任何时长/进度变化 → 再强制播放
old2 = '''                state = self._read(play=True, rate=rate, target=object_id, seek0=start_over)
                vids = self._parse(state)'''
new2 = '''                state = self._read(play=True, rate=rate, target=object_id, seek0=start_over)
                vids = self._parse(state)
                # 卡住检测：有视频但进度/时长三轮不变 → 强制 play 一次
                _sig = (vids[0].get("d", 0), vids[0].get("t", 0)) if vids else None
                if _sig is not None and _sig == getattr(self, "_last_sig", None):
                    self._stall = getattr(self, "_stall", 0) + 1
                    if self._stall >= 3 and self._stall % 3 == 0:
                        try:
                            self._eval(JS_FORCE_PLAY, 8)
                            log.info("播放停滞，已强制恢复")
                        except Exception:  # noqa: BLE001
                            pass
                else:
                    self._stall = 0
                self._last_sig = _sig'''
assert old2 in s, "loop anchor missing"
s = s.replace(old2, new2, 1)

p.write_text(s, encoding="utf-8")
print("browser.py 加强制播放 + 停滞恢复")
