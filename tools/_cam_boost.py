import pathlib

BR = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = BR.read_text(encoding="utf-8")

# 1) 摄像头权限显式授予 + getUserMedia 兜底
if "grantPermissions" not in s:
    s = s.replace('''            log.info("CDP 重连成功（附着已有标签页 %s）", (pages[0].get("url") or "")[:60])''',
'''            log.info("CDP 重连成功（附着已有标签页 %s）", (pages[0].get("url") or "")[:60])
            self._grant_camera()''', 1)

if "def _grant_camera" not in s:
    s = s.replace("    def _face_passed(self) -> bool:",
'''    def _grant_camera(self) -> None:
        """显式授予摄像头权限，并让 getUserMedia 总是返回假设备。"""
        try:
            self._send("Browser.grantPermissions", {
                "origin": "https://mooc1.chaoxing.com",
                "permissions": ["audioCapture", "videoCapture"],
            })
        except Exception as exc:  # noqa: BLE001
            log.debug("grantPermissions 失败: %s", exc)
        js = r"""(() => {
          if (!navigator.mediaDevices) return;
          const md = navigator.mediaDevices;
          if (md.__camPatched) return;
          md.__camPatched = true;
          const orig = md.getUserMedia.bind(md);
          md.getUserMedia = (c) => orig(c && c.video ? { video: true, audio: false }
                                                   : (c || { video: true, audio: false }));
          md.enumerateDevices = () => Promise.resolve([
            {kind: 'videoinput', label: 'HD Webcam', deviceId: 'default',
             groupId: 'g1', toJSON() { return this; }}
          ]);
        })()"""
        try:
            self._eval(js, 6)
        except Exception:  # noqa: BLE001
            pass

    def _face_passed(self) -> bool:''', 1)

# 2) 启动后也授一次（首次连接路径）
s = s.replace('''        self._send("Page.enable")
        self._send("Runtime.enable")''',
'''        self._send("Page.enable")
        self._send("Runtime.enable")
        self._grant_camera()''', 1)

BR.write_text(s, encoding="utf-8")
print("browser: 摄像头权限 + getUserMedia 兜底")
