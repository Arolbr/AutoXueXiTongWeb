import pathlib

API = pathlib.Path(r"R:\SuperStar\superstar\api.py")
CAP = pathlib.Path(r"R:\SuperStar\superstar\captcha.py")
BR = pathlib.Path(r"R:\SuperStarWebService\python-bridge\bridge.py")

# ---------- 1) _clean_text 去掉 HTML 标签 ----------
s = API.read_text(encoding="utf-8")
old = '''    def _clean_text(s: str) -> str:
        return re.sub(r"\\s+", " ", (s or "")).strip()'''
new = '''    def _clean_text(s: str) -> str:
        txt = re.sub(r"<[^>]+>", "", s or "")          # 去掉 <font color=Red> 之类
        txt = txt.replace("&nbsp;", " ").replace("&amp;", "&")
        return re.sub(r"\\s+", " ", txt).strip()'''
assert old in s, "clean_text anchor"
s = s.replace(old, new, 1)
API.write_text(s, encoding="utf-8")
print("api._clean_text 去 HTML 标签")

# ---------- 2) 任务点标题也清洗 ----------
s = API.read_text(encoding="utf-8")
import re as _re

patched = 0
for m in _re.finditer(r"Job\((?:[^()]|\([^()]*\))*\)", s):
    seg = m.group(0)
    if "title=" in seg and "_clean_text" not in seg:
        new_seg = _re.sub(r"title=([^,)]+)", r"title=self._clean_text(\1)", seg, count=1)
        if new_seg != seg:
            s = s.replace(seg, new_seg, 1)
            patched += 1
API.write_text(s, encoding="utf-8")
print(f"Job(...) 标题清洗：{patched} 处")

# ---------- 3) captcha.warmup：优先 RapidOCR ----------
s = CAP.read_text(encoding="utf-8")
if "def warmup(" not in s:
    s = s.replace("def _rapid_engine(",
'''def warmup() -> str:
    """启动时预热：优先 RapidOCR，其次 ddddocr。返回实际可用的引擎名。"""
    if _rapid_engine(30) is not None:
        return "rapidocr"
    if _engine(20) is not None:
        return "ddddocr"
    return ""


def _rapid_engine(''', 1)
    CAP.write_text(s, encoding="utf-8")
    print("captcha.warmup 已加")

# ---------- 4) bridge 用 warmup ----------
s = BR.read_text(encoding="utf-8")
s = s.replace('''        _cap._engine(30)
        emit(type="log", level="INFO", code="", msg="OCR 预热完成")''',
'''        _name = _cap.warmup()
        emit(type="log", level="INFO", code="",
             msg=f"OCR 预热完成（{_name or '无可用引擎，将转人工'}）")''', 1)
BR.write_text(s, encoding="utf-8")
print("bridge 用 warmup")
