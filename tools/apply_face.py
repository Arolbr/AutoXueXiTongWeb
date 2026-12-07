"""人脸自动化：Chrome 假摄像头 + 预置视频（Y4M）。

实现思路（与 CxKitty 同类做法）：
  1. 事先准备一段"本人正脸"的视频/照片，转成 Y4M（Chrome 只认这个格式）
  2. 启动 Chrome 时加：
       --use-fake-ui-for-media-stream            自动允许摄像头权限
       --use-fake-device-for-media-stream        用假摄像头
       --use-file-for-fake-video-capture=xxx.y4m 假摄像头的画面来源
  3. 人脸页面里点"开始/同意"，getUserMedia 拿到的就是那段视频
  4. 不需要真的对着摄像头，也不需要人工

运行：R:\\python\\python.exe -X utf8 R:\\SuperStarWebService\\tools\\apply_face.py
"""
import pathlib

ROOT = pathlib.Path(r"R:\SuperStar")
CFG = ROOT / "superstar/config.py"
BR = ROOT / "superstar/browser.py"
TK = ROOT / "superstar/tasks.py"


# ---------------------------------------------------------------- 1) 配置项 ----
s = CFG.read_text(encoding="utf-8")
if "class FaceCfg" not in s:
    s = s.replace("class VideoCfg:", '''class FaceCfg:
    """人脸核验自动化。y4m 为假摄像头视频源（Chrome 只认 Y4M）。"""

    y4m: str = ""                 # 例如 data/face.y4m；留空=不启用（走人工）
    auto_click: bool = True       # 自动点"开始验证/同意"这类按钮
    wait_seconds: int = 45        # 点完之后等多久算通过


class VideoCfg:''', 1)

    # 挂到 Config 上
    if "face: FaceCfg" not in s:
        import re
        m = re.search(r"(\n    video: VideoCfg = field\(default_factory=VideoCfg\))", s)
        if m:
            s = s[:m.end()] + "\n    face: FaceCfg = field(default_factory=FaceCfg)" + s[m.end():]
    CFG.write_text(s, encoding="utf-8")
    print("config.py: 加 FaceCfg")

# ---------------------------------------------------------------- 2) 启动参数 ----
s = BR.read_text(encoding="utf-8")
if "use-fake-device-for-media-stream" not in s:
    s = s.replace('''        args.insert(1, "--headless=new")''',
'''        # 人脸核验：用假摄像头喂预置视频（Y4M），实现自动过人脸
        _y4m = (getattr(getattr(self.cfg, "face", None), "y4m", "") or "").strip()
        if _y4m:
            _p = Path(_y4m)
            if not _p.is_absolute():
                _p = (Path(self.cfg.storage.data_dir).parent / _y4m).resolve()
            if _p.exists():
                args.insert(1, "--use-fake-ui-for-media-stream")
                args.insert(2, "--use-fake-device-for-media-stream")
                args.insert(3, f"--use-file-for-fake-video-capture={_p}")
                log.info("人脸自动化：假摄像头视频源 %s", _p.name)
            else:
                log.warning("人脸视频不存在，退化为人工：%s", _p)

        args.insert(1, "--headless=new")''', 1)
    BR.write_text(s, encoding="utf-8")
    print("browser.py: 假摄像头参数")

# ---------------------------------------------------------------- 3) 自动点按钮 ----
JS = r'''
JS_FACE_CONFIRM = r"""(() => {
  // 常见人脸页的"开始验证 / 同意 / 继续"按钮
  const words = ['开始验证', '开始人脸', '同意并继续', '同意', '继续', '开始采集', '开始检测', '确认'];
  let n = 0;
  function walk(doc, depth) {
    if (depth > 4) return;
    try {
      const els = [...doc.querySelectorAll('button,a,div,span')];
      for (const e of els) {
        const t = (e.innerText || '').replace(/\s+/g, '').trim();
        if (!t || t.length > 12) continue;
        if (words.some(w => t === w || t.includes(w))) {
          try { e.click(); n++; } catch (err) {}
          if (n >= 3) return;
        }
      }
      doc.querySelectorAll('iframe').forEach(f => {
        try { if (f.contentDocument) walk(f.contentDocument, depth + 1); } catch (err) {}
      });
    } catch (err) {}
  }
  walk(document, 0);
  return n;
})()"""
'''

if "JS_FACE_CONFIRM" not in s:
    s = s.replace("JS_OPEN_VIDEO_CARD = ", JS.strip() + "\n\nJS_OPEN_VIDEO_CARD = ", 1)
    BR.write_text(s, encoding="utf-8")
    print("browser.py: 加 JS_FACE_CONFIRM")

# ---------------------------------------------------------------- 4) 人脸页处理 ----
s = TK.read_text(encoding="utf-8")
if "face_auto" not in s:
    s = s.replace('''                if not vids and self.page_face_required():''',
'''                if not vids and self.page_face_required():''', 1)
TK.write_text(s, encoding="utf-8")

print("done")
