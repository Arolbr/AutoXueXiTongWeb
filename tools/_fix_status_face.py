import pathlib

ROOT = pathlib.Path(r"R:\SuperStar")

# ---------- 1) 前端状态映射：兼容小写/未知值 ----------
p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\status.ts")
s = p.read_text(encoding="utf-8")
if "failed" not in s:
    s = s.replace('export const STATUS_TEXT: Record<string, string> = {',
'''export const STATUS_TEXT: Record<string, string> = {
  finished: "完成",
  failed: "失败",
  running: "运行中",
  stopped: "中断",
  pending: "等待中",''', 1)
    s = s.replace('export const STATUS_CLASS: Record<string, string> = {',
'''export const STATUS_CLASS: Record<string, string> = {
  finished: "st-done",
  failed: "st-failed",
  running: "st-running",
  stopped: "st-stopped",
  pending: "st-pending",''', 1)
    s = s.replace('export function statusText(s: string): string { return STATUS_TEXT[s] || s; }',
                  'export function statusText(s: string): string {\n  const k = String(s || "").toLowerCase();\n  return STATUS_TEXT[s] || STATUS_TEXT[k] || s || "未知";\n}', 1)
    p.write_text(s, encoding="utf-8")
    print("status.ts 兼容小写状态")

# ---------- 2) faceapi：失败冷却，避免每个视频都卡 45s ----------
p = pathlib.Path(ROOT / "superstar/faceapi.py")
s = p.read_text(encoding="utf-8")
if "_COOLDOWN_UNTIL" not in s:
    s = s.replace('def submit(api: Any, jpg_path: str | Path, ids: dict[str, str]) -> bool:',
'''_COOLDOWN_UNTIL = 0.0        # 失败后冷却，避免每个视频都白等
_COOLDOWN_SEC = 600


def _in_cooldown() -> float:
    import time as _t
    left = _COOLDOWN_UNTIL - _t.time()
    return max(0.0, left)


def submit(api: Any, jpg_path: str | Path, ids: dict[str, str]) -> bool:''', 1)

    s = s.replace('''    session = _session_of(api)
    if session is None:''',
'''    import time as _t

    left = _in_cooldown()
    if left > 0:
        log.info("人脸接口提交冷却中（还剩 %d 秒），跳过", int(left))
        return False

    session = _session_of(api)
    if session is None:''', 1)

    # 所有失败点统一置冷却
    s = s.replace('''        log.warning("取云盘 token 失败: %s", r.text[:120])
        return False''',
'''        log.warning("取云盘 token 失败: %s", r.text[:120])
        globals()["_COOLDOWN_UNTIL"] = _t.time() + _COOLDOWN_SEC
        return False''', 1)
    s = s.replace('''        log.warning("取云盘 token 异常: %s", exc)
        return False''',
'''        log.warning("取云盘 token 异常: %s", exc)
        globals()["_COOLDOWN_UNTIL"] = _t.time() + _COOLDOWN_SEC
        return False''', 1)
    s = s.replace('''            log.warning("人脸上传失败: result=%s msg=%s 全文=%s",''',
'''            globals()["_COOLDOWN_UNTIL"] = _t.time() + _COOLDOWN_SEC
            log.warning("人脸上传失败: result=%s msg=%s 全文=%s",''', 1)

    # 成功则清冷却
    s = s.replace('''    return ok''', '''    if ok:
        globals()["_COOLDOWN_UNTIL"] = 0.0
    else:
        globals()["_COOLDOWN_UNTIL"] = _t.time() + _COOLDOWN_SEC
    return ok''', 1)
    p.write_text(s, encoding="utf-8")
    print("faceapi 加失败冷却")

# ---------- 3) hook 超时 45s → 20s ----------
p = pathlib.Path(ROOT / "superstar/browser.py")
s = p.read_text(encoding="utf-8")
s = s.replace("ok = bool(_fut.result(timeout=45))", "ok = bool(_fut.result(timeout=20))", 1)
s = s.replace('log.warning("人脸接口提交超时（>45s），改用假摄像头")',
              'log.warning("人脸接口提交超时（>20s），改用假摄像头")', 1)
p.write_text(s, encoding="utf-8")
print("hook 超时改 20s")
