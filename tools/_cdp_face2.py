import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
FA = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")
TK = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")

# ---------------- 1) CDP 掉线：重新附着到已有标签页，而不是新开空白页 ----------------
s = BR.read_text(encoding="utf-8")
old = '''    def _ensure_ws(self) -> None:
        """CDP 连接掉了就重连一次；重连失败给出可读异常。"""
        if self.ws is not None:
            return
        try:
            log.warning("CDP 连接已断开，尝试重连…")
            self._open_tab()                     # 复用建标签页逻辑（内含 CDP 连接）
            log.info("CDP 重连成功")
        except Exception as exc:  # noqa: BLE001
            raise NetworkError(f"浏览器连接已断开且重连失败: {exc}") from exc'''
new = '''    def _ensure_ws(self) -> None:
        """CDP 连接掉了：优先重连到"原来那个标签页"，实在没有才新开。"""
        if self.ws is not None:
            return
        log.warning("CDP 连接已断开，尝试重连…")
        try:
            targets = requests.get(f"http://127.0.0.1:{self._port}/json/list", timeout=5).json()
            pages = [t for t in targets if t.get("type") == "page"]
            if self.tab_id:
                pages.sort(key=lambda t: 0 if t.get("id") == self.tab_id else 1)
            if pages:
                ws_url = pages[0].get("webSocketDebuggerUrl")
                self.tab_id = pages[0].get("id", self.tab_id)
                self.ws = websocket.create_connection(ws_url, timeout=30, suppress_origin=True)
                self._send("Page.enable")
                self._send("Runtime.enable")
                log.info("CDP 重连成功（附着已有标签页 %s）", (pages[0].get("url") or "")[:60])
                return
        except Exception as exc:  # noqa: BLE001
            log.debug("附着已有标签页失败: %s", exc)

        try:
            self._open_tab()
            if getattr(self, "_last_url", ""):
                try:
                    self._send("Page.navigate", {"url": self._last_url})
                    time.sleep(2)
                except Exception:  # noqa: BLE001
                    pass
            log.info("CDP 重连成功（新建标签页）")
        except Exception as exc:  # noqa: BLE001
            raise NetworkError(f"浏览器连接已断开且重连失败: {exc}") from exc'''
assert old in s, "_ensure_ws anchor missing"
s = s.replace(old, new, 1)
BR.write_text(s, encoding="utf-8")
print("browser.py 重连改为附着原标签页")

# ---------------- 2) faceapi：每一步失败都打原因 ----------------
s = FA.read_text(encoding="utf-8")
s = s.replace('''    session = _session_of(api)
    if session is None or not Path(jpg_path).exists():
        log.warning("人脸接口提交跳过：session 或照片缺失")
        return False''',
'''    session = _session_of(api)
    if session is None:
        log.warning("人脸接口提交跳过：拿不到 session")
        return False
    if not Path(jpg_path).exists():
        log.warning("人脸接口提交跳过：照片不存在 %s", jpg_path)
        return False''', 1)

s = s.replace('''        object_id = js.get("objectId")
        if not object_id:
            log.warning("人脸上传失败: %s", str(js)[:150])
            return False''',
'''        object_id = js.get("objectId")
        if not object_id:
            log.warning("人脸上传失败: result=%s msg=%s 全文=%s",
                        js.get("result"), js.get("msg") or js.get("message"), str(js)[:200])
            return False''', 1)

s = s.replace('''    params = {
        "courseId": ids.get("courseId", ""),''',
'''    log.info("提交人脸参数: courseId=%s clazzId=%s cpi=%s chapterId=%s",
             ids.get("courseId", ""), ids.get("clazzId", ""),
             ids.get("cpi", ""), ids.get("chapterId", ""))
    params = {
        "courseId": ids.get("courseId", ""),''', 1)
FA.write_text(s, encoding="utf-8")
print("faceapi 失败原因细化")

# ---------------- 3) tasks：没有 jpg 时从 y4m 第一帧还原 ----------------
s = TK.read_text(encoding="utf-8")
if "_jpg_from_y4m" not in s:
    s = s.replace("from . import faceapi",
'''from . import faceapi


def _jpg_from_y4m(y4m: str) -> str:
    """没有原图时，从 y4m 第一帧还原一张灰度 jpg（接口提交用）。"""
    try:
        import struct
        from pathlib import Path as _P

        from PIL import Image

        p = _P(y4m)
        if not p.exists():
            return ""
        with p.open("rb") as f:
            header = f.readline().decode("ascii", "ignore")
            if not header.startswith("YUV4MPEG2"):
                return ""
            w = h = 0
            for tok in header.split():
                if tok.startswith("W"):
                    w = int(tok[1:])
                elif tok.startswith("H"):
                    h = int(tok[1:])
            if not (w and h):
                return ""
            line = f.readline()
            if not line.startswith(b"FRAME"):
                return ""
            y_plane = f.read(w * h)
            if len(y_plane) < w * h:
                return ""
        img = Image.frombytes("L", (w, h), y_plane).convert("RGB")
        out = p.with_suffix(".jpg")
        img.save(out, format="JPEG", quality=92)
        return str(out)
    except Exception:  # noqa: BLE001
        return ""''', 1)

    s = s.replace('''                    jpg = _os.environ.get("SUPERSTAR_FACE_JPG", "") or (getattr(cfg.face, "jpg", "") or "")
                    if not jpg or not _P(jpg).exists():
                        return False''',
'''                    jpg = _os.environ.get("SUPERSTAR_FACE_JPG", "") or (getattr(cfg.face, "jpg", "") or "")
                    if not jpg or not _P(jpg).exists():
                        # 没有原图：从 y4m 还原一张
                        y4m = _os.environ.get("SUPERSTAR_FACE_Y4M", "") or ""
                        jpg = _jpg_from_y4m(y4m) if y4m else ""
                    if not jpg or not _P(jpg).exists():
                        return False''', 1)
TK.write_text(s, encoding="utf-8")
print("tasks.py 支持从 y4m 还原 jpg")
