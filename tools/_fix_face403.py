"""修两件事：
1) 人脸：点不到按钮也别急着判失败——只要回到播放页（有 video 且时长>0）就算通过
2) 接口模式 403(E1003)：立刻转浏览器播放，不再白试第二轮
"""
import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
TK = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")

# ---------------- 1) 人脸：加"回到播放页"判定 ----------------
s = BR.read_text(encoding="utf-8")

JS = '''
JS_FACE_STATE = r"""(() => {
  const v = document.querySelector('video');
  const mask = document.querySelector('.chapterVideoFaceMaskDiv, .faceMask, [class*="faceMask"]');
  const body = (document.body && document.body.innerText) || '';
  const hint = /人脸|实人|实名认证|请使用手机/.test(body);
  return JSON.stringify({
    hasVideo: !!v,
    dur: v ? Number(v.duration || 0) : 0,
    hasMask: !!mask,
    hint: hint
  });
})()"""
'''

if "JS_FACE_STATE" not in s:
    s = s.replace("JS_FACE_CONFIRM = ", JS.strip() + "\n\nJS_FACE_CONFIRM = ", 1)

# wait_face_clear 里：轮询时同时判断"是否已回到播放页"
old = '''            auto_deadline = time.time() + int(getattr(face_cfg, "wait_seconds", 45) or 45)
            while time.time() < auto_deadline:
                time.sleep(2)
                try:
                    if not self.page_face_required():
                        log.info("核验自动化：已通过")
                        return True
                except Exception:  # noqa: BLE001
                    return True'''
new = '''            auto_deadline = time.time() + int(getattr(face_cfg, "wait_seconds", 45) or 45)
            while time.time() < auto_deadline:
                time.sleep(2)
                if self._face_passed():
                    log.info("核验自动化：已通过")
                    return True'''
assert old in s, "face loop anchor missing"
s = s.replace(old, new, 1)

# 新增 _face_passed()
if "def _face_passed" not in s:
    s = s.replace("    def wait_face_clear(self, minutes: int = 10) -> bool:",
'''    def _face_passed(self) -> bool:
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
        return False

    def wait_face_clear(self, minutes: int = 10) -> bool:''', 1)

# 人工等待循环也用同一个判定（原来只判断 page_face_required）
s = s.replace('''            try:
                if not self.page_face_required():
                    return True
            except Exception:  # noqa: BLE001
                return True''',
'''            if self._face_passed():
                return True''', 1)

BR.write_text(s, encoding="utf-8")
print("browser.py 人脸判定增强")

# ---------------- 2) 接口模式 403 → 直接转浏览器 ----------------
s = TK.read_text(encoding="utf-8")
old2 = '''            except Exception as exc:  # noqa: BLE001
                log.warning("接口模式异常（第 %d 轮）: %s", attempt, exc)
                api_stat = TaskStat(kind="video", title=job.title, note=f"接口模式异常: {exc}")
            if api_stat is not None and api_stat.ok:
                return api_stat
            if attempt < rounds:'''
new2 = '''            except Exception as exc:  # noqa: BLE001
                msg = str(exc)
                api_stat = TaskStat(kind="video", title=job.title, note=f"接口模式异常: {exc}")
                # 403/风控拒绝接口上报：这类任务点只能真播，别浪费第二轮
                if "403" in msg or "E1003" in msg:
                    log.warning("该视频接口上报被拒（403），直接改用浏览器真播：%s", job.title[:26])
                    break
                log.warning("接口模式异常（第 %d 轮）: %s", attempt, exc)
            if api_stat is not None and api_stat.ok:
                return api_stat
            if attempt < rounds:'''
assert old2 in s, "api loop anchor missing"
s = s.replace(old2, new2, 1)
TK.write_text(s, encoding="utf-8")
print("tasks.py 403 直接降级浏览器")
