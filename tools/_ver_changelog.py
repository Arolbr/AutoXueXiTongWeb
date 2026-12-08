import pathlib

ROOT = pathlib.Path(r"R:\SuperStar")
INIT = ROOT / "superstar/__init__.py"
CL = ROOT / "docs/CHANGELOG.md"

# 1) 版本号 1.34 -> 2.11
s = INIT.read_text(encoding="utf-8")
s = s.replace('VERSION = "1.34"', 'VERSION = "2.11"', 1)
INIT.write_text(s, encoding="utf-8")
print("VERSION -> 2.11")

# 2) CHANGELOG 顶部插入 2.11 段
entry = '''## 2.11
人脸 / 验证码 / 视频三条主链路的稳定性重做，外加并发与回收。

**人脸核验**
- 新增 `faceapi.py`：移植 CxKitty 的接口方案——取云盘 token → 上传照片（LSB 微扰）→ `clientfacecheckstatus` 提交，成功即通过
- 接口失败自动降级：假摄像头（`--use-fake-device-for-media-stream` + Y4M）→ 人工扫码
- 通过判定改为「遮罩消失 或 可见 video 正在播放且 t>0.5s」，不再被遮罩后隐藏的 video 误判成功
- 新增 `FACE_LOCK`：多泳道同时遇到人脸时串行处理，避免抢同一张标签页
- 上传素材统一产出 `.jpg`（真彩，给接口）+ `.y4m`（给假摄像头），由 `tools/prep_face.py` 一次生成
- 接口失败进入 10 分钟冷却，后续视频不再逐条等超时

**验证码**
- OCR 优先 RapidOCR，ddddocr 作为后备；启动时主线程预热（子线程初始化 onnxruntime 会死锁）
- ddddocr 加载/识别都加超时（20s / 12s），引擎不可用时立即转人工，不再空转 8 轮
- 登录流程补上 `PROMPT_HOOK`，验证码走网页弹窗；非交互环境也能弹

**登录**
- 密码接口通过但会话校验页异常时，若已拿到 `_uid` cookie 则按成功处理（避免误报密码错）
- 登录整体加 110 秒看门狗，卡住也会给出明确错误

**视频**
- 接口上报遇 403（E1003）立即改浏览器真播，并记住该课程后续不再试接口
- 新增 `force_play()`：JS 播放失败则用 CDP 发真实鼠标点击（绕过 autoplay 限制）
- 停滞检测只在「有真实时长的 video」上生效，日志降噪
- 单课时间上限默认改为 0（不限制）

**并发与资源**
- 扫描改为 3 路并发，且视频任务点优先入队（96 章从 ~3 分钟降到 ~1 分钟）
- 僵尸 Chrome 清扫：每 3 分钟扫一次，任务不在运行中的 `chrome-profile-<taskId>-*` 进程直接杀掉
- 任务结束按 profile 精确回收并删除目录，7 天前的 profile 目录自动清理

**其它**
- 任务点标题清理 HTML 标签（`<font color=Red>` 之类）
- 代理探活：配置的代理连不上时本次运行自动直连

'''
s = CL.read_text(encoding="utf-8")
if "## 2.11" not in s:
    head, rest = s.split("\n\n", 1) if "\n\n" in s else (s, "")
    # 插到版本号规则说明之后
    marker = "每次改代码都要 +1，并在本文件留一行。\n"
    if marker in s:
        s = s.replace(marker, marker + "\n" + entry, 1)
    else:
        s = entry + "\n" + s
    CL.write_text(s, encoding="utf-8")
    print("CHANGELOG 已加 2.11")

# 3) 版本号规则行更新
s = CL.read_text(encoding="utf-8")
s = s.replace("次版本到 36 进位（1.36 → 2.1）", "次版本到 36 进位（1.36 → 2.1，2.10 → 2.11）", 1)
CL.write_text(s, encoding="utf-8")
