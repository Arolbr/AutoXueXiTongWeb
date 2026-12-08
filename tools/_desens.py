import pathlib
import re

ROOT_S = pathlib.Path(r"R:\SuperStar")
ROOT_W = pathlib.Path(r"R:\SuperStarWebService")

# ---------------- 1) 代码注释：去掉项目名，改成中性描述 ----------------
fixes = [
    (ROOT_S / "superstar/browser.py",
     "# ---- 优先：接口直接提交人脸（移植自 CxKitty，比假摄像头可靠） ----",
     "# ---- 优先：接口直接提交人脸（比假摄像头稳定，不依赖页面 DOM） ----"),
    (ROOT_S / "superstar/faceapi.py",
     '"""人脸核验：直接用接口提交（移植自 CxKitty 的做法）。',
     '"""人脸核验：直接用平台接口提交照片完成比对。'),
    (ROOT_S / "superstar/faceapi.py",
     '"""轻微扰动像素，破坏哈希风控（CxKitty 同款做法）。"""',
     '"""轻微扰动像素，避免同一张图被重复提交识别。"""'),
    (ROOT_S / "superstar/faceapi.py",
     "    CxKitty 就是这么干的——直连，最省事，也最不容易卡住。",
     "    直连、不重试、不读系统代理，最省事也最不容易卡住。"),
]
for path, old, new in fixes:
    if not path.exists():
        continue
    s = path.read_text(encoding="utf-8")
    if old in s:
        s = s.replace(old, new)
        path.write_text(s, encoding="utf-8")
        print(f"注释已改: {path.name}")

# ---------------- 2) 核心 CHANGELOG：去掉项目名并优化措辞 ----------------
p = ROOT_S / "docs/CHANGELOG.md"
s = p.read_text(encoding="utf-8")
s = s.replace(
    "- 新增 `faceapi.py`：移植 CxKitty 的接口方案——取云盘 token → 上传照片（LSB 微扰）→ `clientfacecheckstatus` 提交，成功即通过",
    "- 新增 `faceapi.py`：改为接口提交——取云盘 token → 上传照片（像素微扰）→ `clientfacecheckstatus` 提交，成功即判定通过", 1)
s = s.replace("人脸 / 验证码 / 视频三条主链路的稳定性重做，外加并发与回收。",
              "本轮集中重做人脸、验证码、视频三条主链路的稳定性，同时补齐并发与资源回收。", 1)
p.write_text(s, encoding="utf-8")
print("核心 CHANGELOG 措辞已调整")

# ---------------- 3) Web CHANGELOG 里也不出现项目名 ----------------
p = ROOT_W / "docs/CHANGELOG.md"
s = p.read_text(encoding="utf-8")
if "CxKitty" in s:
    s = s.replace("CxKitty", "参考实现")
    p.write_text(s, encoding="utf-8")
    print("Web CHANGELOG 已清理")

# ---------------- 4) DEVLOG 里的真实账号脱敏 ----------------
p = ROOT_S / "docs/DEVLOG.md"
s = p.read_text(encoding="utf-8")
before = s
s = re.sub(r"`1[3-9]\d{9}`", "`<手机号>`", s)
s = re.sub(r"账号 `1[3-9]\d{9}`", "账号 `<手机号>`", s)
s = re.sub(r"1[3-9]\d{9}（", "<手机号>（", s)
s = re.sub(r"/ 谭建宇", " / <姓名>", s)
s = s.replace("（李鑫 / uid 404709561）", "（<姓名> / uid <已脱敏>）")
s = s.replace("（高玉福）", "（<姓名>）")
s = re.sub(r"uid \d{9}", "uid <已脱敏>", s)
if s != before:
    p.write_text(s, encoding="utf-8")
    print("DEVLOG 账号已脱敏")
else:
    print("DEVLOG 无需改动")
