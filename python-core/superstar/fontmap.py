"""学习通字体混淆（font-cxsecret）反混淆。

原理
----
学习通把题目文字换成"生僻字"，再用自定义字体把这些码位渲染成正确的字形：
屏幕上是「病毒」，DOM 里是「病嬿嬾孀」。

所以 DOM 文本对 AI 完全无意义，错题率就是这么来的。

做法
----
1. 在页面里找 `@font-face`（family 含 cxsecret，或任意自定义字体），拿字体文件字节；
2. 用 fontTools 解析 cmap，得到「假码位 → 字形」；
3. 用 PIL 把每个字形渲染成位图，和系统字体（simhei/simsun）渲染的常用汉字逐像素比对，
   字形完全一样 → 这个假码位其实就是那个汉字；
4. 生成映射表缓存到 data/fontmap-<sha1>.json，之后同一字体直接复用。
"""
from __future__ import annotations

import hashlib
import io
import json
import re
from pathlib import Path

import numpy as np

from .logger import get

log = get("fontmap")

CACHE_DIR = Path("data")
SIZE = 24           # 位图边长：24 已经足够区分字形，比 32 快近一倍
MAX_DIST = 0.18     # 归一化距离阈值，超过认为没匹配上


# ---------------------------------------------------------------- 候选字 ----
def _candidates() -> list[str]:
    """常用汉字（GB2312 可编码的那些）+ ASCII，约 6800 个。"""
    out: list[str] = [chr(c) for c in range(0x20, 0x7F)]
    for hi in range(0xB0, 0xF8):
        for lo in range(0xA1, 0xFF):
            try:
                ch = bytes([hi, lo]).decode("gb2312")
            except Exception:  # noqa: BLE001
                continue
            if ch not in out:
                out.append(ch)
    return out


_CAND_CACHE: tuple[list[str], np.ndarray] | None = None


_FONT_CACHE: dict[str, object] = {}
_CAND_FILE = CACHE_DIR / f"fontcand{SIZE}.npy"


def _font_obj(font_bytes: bytes):
    """缓存 FreeType 字体对象：ImageFont.truetype 每次都要重新解析字体，6800 次就是灾难。"""
    from PIL import ImageFont

    key = hashlib.sha1(font_bytes).hexdigest()[:16]
    obj = _FONT_CACHE.get(key)
    if obj is None:
        obj = ImageFont.truetype(io.BytesIO(font_bytes), SIZE)
        _FONT_CACHE[key] = obj
    return obj


def _render(font_bytes: bytes, text: str) -> np.ndarray | None:
    from PIL import Image, ImageDraw

    try:
        f = _font_obj(font_bytes)
    except Exception:  # noqa: BLE001
        return None
    img = Image.new("L", (SIZE, SIZE), 255)
    ImageDraw.Draw(img).text((2, 0), text, font=f, fill=0)
    arr = np.asarray(img, dtype=np.float32) / 255.0
    return 1.0 - arr          # 黑底白字，便于比较


def _candidate_matrix() -> tuple[list[str], np.ndarray]:
    global _CAND_CACHE
    if _CAND_CACHE is not None:
        return _CAND_CACHE
    chars = _candidates()
    font_file = b""
    for p in ("C:/Windows/Fonts/simhei.ttf", "C:/Windows/Fonts/simsun.ttc"):
        try:
            font_file = Path(p).read_bytes()
            break
        except Exception:  # noqa: BLE001
            continue
    if not font_file:
        log.warning("找不到系统字体（simhei/simsun），无法建映射")
        _CAND_CACHE = (chars, np.zeros((0, SIZE * SIZE), dtype=np.float32))
        return _CAND_CACHE
    if _CAND_FILE.exists():
        try:
            keep = json.loads(_CAND_FILE.with_suffix(".json").read_text(encoding="utf-8"))
            mat = np.load(_CAND_FILE)
            if len(keep) == len(mat):
                _CAND_CACHE = (keep, mat)
                return _CAND_CACHE
        except Exception:  # noqa: BLE001
            pass

    vecs = []
    keep: list[str] = []
    for ch in chars:
        v = _render(font_file, ch)
        if v is None:
            continue
        vecs.append(v.reshape(-1))
        keep.append(ch)
    mat = np.stack(vecs) if vecs else np.zeros((0, SIZE * SIZE), dtype=np.float32)
    _CAND_CACHE = (keep, mat)
    try:
        CACHE_DIR.mkdir(parents=True, exist_ok=True)
        np.save(_CAND_FILE, mat)
        _CAND_FILE.with_suffix(".json").write_text(json.dumps(keep, ensure_ascii=False), encoding="utf-8")
    except Exception:  # noqa: BLE001
        pass
    return _CAND_CACHE


# ---------------------------------------------------------------- 字体解析 ----
def _font_to_bytes(raw: bytes) -> bytes:
    """woff/woff2 → ttf（PIL 只认 ttf）。"""
    if raw[:4] in (b"\x00\x01\x00\x00", b"OTTO", b"true"):
        return raw
    from fontTools.ttLib import TTFont

    f = TTFont(io.BytesIO(raw))
    f.flavor = None
    buf = io.BytesIO()
    f.save(buf)
    return buf.getvalue()


def build_mapping(font_raw: bytes, wanted: str = "") -> dict[str, str]:
    """字形比对，返回 {假字: 真字}。

    wanted: 页面里实际出现过的字符。只还原这些，不然一个全量中文字体
    有两万多码位，逐个渲染要十几分钟（实测踩过）。
    """
    from fontTools.ttLib import TTFont

    try:
        ttf = _font_to_bytes(font_raw)
    except Exception as exc:  # noqa: BLE001
        log.warning("字体转换失败: %s", exc)
        return {}

    try:
        tt = TTFont(io.BytesIO(ttf))
        cmap: dict[int, str] = {}
        for table in tt["cmap"].tables:
            cmap.update(table.cmap)
    except Exception as exc:  # noqa: BLE001
        log.warning("字体解析失败: %s", exc)
        return {}

    chars, mat = _candidate_matrix()
    if not len(chars):
        return {}

    if wanted:
        codes = [ord(c) for c in dict.fromkeys(wanted) if ord(c) in cmap]
    else:
        codes = [c for c in cmap if 0x4E00 <= c <= 0x9FFF][:1500]

    mapping: dict[str, str] = {}
    for code in codes:
        fake = chr(code)
        if not (0x4E00 <= code <= 0x9FFF or 0x20 <= code <= 0x7E):
            continue
        v = _render(ttf, fake)
        if v is None:
            continue
        vec = v.reshape(-1)
        if not vec.any():
            continue
        d = np.abs(mat - vec).mean(axis=1)
        idx = int(d.argmin())
        if d[idx] <= MAX_DIST:
            real = chars[idx]
            if real != fake:
                mapping[fake] = real
    return mapping


# ---------------------------------------------------------------- OCR 字形识别 ----
_GLYPH_OCR = None


def _glyph_ocr():
    """按需加载 RapidOCR（只用于识别“混淆字体渲染出的单个字形”，不是整页截图 OCR）。"""
    global _GLYPH_OCR
    if _GLYPH_OCR is None:
        from rapidocr_onnxruntime import RapidOCR

        _GLYPH_OCR = RapidOCR()
    return _GLYPH_OCR


def _fake_chars(font_raw: bytes) -> list[str]:
    """返回字体 cmap 里实际被替换的汉字码位（真正的“假字”）。"""
    from fontTools.ttLib import TTFont

    try:
        tt = TTFont(io.BytesIO(_font_to_bytes(font_raw)))
        cmap: dict[int, str] = {}
        for table in tt["cmap"].tables:
            cmap.update(table.cmap)
        return [chr(c) for c in cmap if 0x4E00 <= c <= 0x9FFF]
    except Exception as exc:  # noqa: BLE001
        log.debug("解析字体 cmap 失败: %s", exc)
        return []


def _render_fake_rows(font_raw: bytes, chars: list[str], size: int, per_row: int) -> bytes:
    """把混淆字形渲染成干净的白底黑字多行文本（用字体自身渲染，屏幕上显示的就是真字）。"""
    from PIL import Image, ImageDraw, ImageFont

    pf = ImageFont.truetype(io.BytesIO(font_raw), size)
    rows = [chars[i : i + per_row] for i in range(0, len(chars), per_row)]
    cell_w, cell_h, gap, row_gap = size + 12, size + 20, 18, 30
    width = per_row * cell_w + (per_row - 1) * gap + 40
    height = len(rows) * cell_h + (len(rows) - 1) * row_gap + 40
    img = Image.new("RGB", (width, height), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    for r, row in enumerate(rows):
        for c, ch in enumerate(row):
            draw.text((20 + c * (cell_w + gap), 20 + r * (cell_h + row_gap)), ch, font=pf, fill=(0, 0, 0))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def _ocr_read_rows(png: bytes, per_row: int, n_rows: int, size: int) -> str:
    """识别渲染出的多行字形，按行/列坐标还原顺序；长度对不上返回空串（本轮作废）。"""
    from PIL import Image

    engine = _glyph_ocr()
    result, _ = engine(np.asarray(Image.open(io.BytesIO(png)).convert("RGB")))
    items: list[tuple[float, float, str]] = []
    for it in (result or []):
        try:
            box, txt = it[0], str(it[1]).strip()
            xs = [float(p[0]) for p in box]
            ys = [float(p[1]) for p in box]
        except Exception:  # noqa: BLE001
            continue
        if txt:
            items.append((sum(ys) / len(ys), min(xs), txt))
    if not items:
        return ""
    cell_h, row_gap = size + 20, 30
    row_centers = [20 + r * (cell_h + row_gap) + cell_h / 2 for r in range(n_rows)]
    rows_txt: list[list[tuple[float, str]]] = [[] for _ in range(n_rows)]
    for cy, x, txt in items:
        ri = min(range(n_rows), key=lambda i: abs(row_centers[i] - cy))
        rows_txt[ri].append((x, txt))
    out = []
    for arr in rows_txt:
        arr.sort(key=lambda t: t[0])
        out.append("".join(t for _, t in arr))
    return "".join(out)


def build_mapping_ocr(font_raw: bytes, wanted: str = "") -> dict[str, str]:
    """用 RapidOCR 识别“内嵌混淆字体渲染出的字形”，构建 {假字: 真字} 映射。

    为什么不用整页截图 OCR：整页截图会受裁切、滚动、排版影响，选项常漏；这里直接拿
    页面内嵌的 @font-face 字体，把假字用该字体渲染成干净文本行再识别，等价于把
    字体 cmap 的“假码位→真字形”反向还原，速度更快、题干和选项都能保留。
    """
    from collections import Counter

    try:
        ttf_bytes = _font_to_bytes(font_raw)
    except Exception as exc:  # noqa: BLE001
        log.debug("混淆字体转换失败: %s", exc)
        return {}
    chars = _fake_chars(ttf_bytes)
    if not chars:
        return {}
    if wanted:
        used = [c for c in chars if c in set(wanted)]
        if used:
            chars = used
    n = len(chars)
    if n < 2:
        return {}
    # 选择每行字数，避免最后一行只剩 1 个字（单字 OCR 检测不到）
    per_row = 9
    for cand in (9, 8, 10, 11, 12, 7, 6, 5, 4, 3):
        if n < cand:
            per_row = max(2, n)
            break
        rem = n % cand
        if rem == 0 or rem >= 2:
            per_row = cand
            break
    n_rows = (n + per_row - 1) // per_row
    passes: list[str] = []
    for size in (56, 64, 48):
        try:
            png = _render_fake_rows(ttf_bytes, chars, size, per_row)
        except Exception as exc:  # noqa: BLE001
            log.debug("渲染混淆字形失败: %s", exc)
            continue
        txt = _ocr_read_rows(png, per_row, n_rows, size)
        if len(txt) == n:
            passes.append(txt)
        else:
            log.debug("字形 OCR 数量不匹配（size=%d：%d/%d）", size, len(txt), n)
    if not passes:
        return {}
    mapping: dict[str, str] = {}
    for i, fake in enumerate(chars):
        real, _cnt = Counter(p[i] for p in passes).most_common(1)[0]
        if real and real != fake and len(real) == 1:
            mapping[fake] = real
    return mapping


# ---------------------------------------------------------------- 缓存 ----
def _cache_path(font_raw: bytes) -> Path:
    h = hashlib.sha1(font_raw).hexdigest()[:16]
    return CACHE_DIR / f"fontmap-ocr-{h}.json"


def cached_mapping(font_raw: bytes) -> dict[str, str]:
    path = _cache_path(font_raw)
    if path.exists():
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001
            pass
    return {}


def mapping_for(font_raw: bytes, wanted: str = "") -> dict[str, str]:
    path = _cache_path(font_raw)
    if path.exists():
        try:
            cached = json.loads(path.read_text(encoding="utf-8"))
            if cached:
                return cached
        except Exception:  # noqa: BLE001
            pass
    # 首选“混淆字体自身渲染 + 字形 OCR”：不依赖系统字体是否与原字体一致。
    # 永远构建该字体的完整映射再缓存，避免同字体下一套题的部分字不在 wanted 里而漏还原。
    mp = build_mapping_ocr(font_raw, "")
    if not mp:
        mp = build_mapping(font_raw, wanted)   # 没有 OCR 引擎时的像素比对兜底
    if mp:
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(mp, ensure_ascii=False), encoding="utf-8")
        except Exception:  # noqa: BLE001
            pass
    return mp


def mapping_has(mapping: dict[str, str], ch: str) -> bool:
    return ch in mapping or not (0x4E00 <= ord(ch) <= 0x9FFF)


def apply(mapping: dict[str, str], text: str) -> str:
    if not mapping or not text:
        return text
    return "".join(mapping.get(ch, ch) for ch in text)


# ---------------------------------------------------------------- 页面采集 ----
JS_FONT_URLS = r"""(()=>{
  const urls=[];
  const push=(s)=>{ if(s && urls.indexOf(s)<0) urls.push(s); };
  for (const ss of document.styleSheets){
    try{
      for (const r of ss.cssRules){
        const t=r.cssText||'';
        if(r.type===5 || /@font-face/i.test(t)){
          const m=t.match(/url\(["']?([^"')]+)["']?\)/i);
          if(m) push(m[1]);
        }
      }
    }catch(e){}
  }
  document.querySelectorAll('style').forEach(s=>{
    const t=s.textContent||'';
    if(/@font-face/i.test(t)){
      const re=/url\(["']?([^"')]+)["']?\)/gi; let m;
      while((m=re.exec(t))) push(m[1]);
    }
  });
  return JSON.stringify(urls.slice(0,8));
})()"""

JS_FETCH_B64 = r"""(async(url)=>{
  try{
    const r = await fetch(url, {credentials:'include'});
    const b = await r.arrayBuffer();
    let s=''; const u=new Uint8Array(b);
    for(let i=0;i<u.length;i++) s+=String.fromCharCode(u[i]);
    return JSON.stringify({ok:true, size:u.length, b64:btoa(s)});
  }catch(e){ return JSON.stringify({ok:false, err:String(e)}); }
})"""


def _data_uri_bytes(u: str) -> bytes:
    """解码 @font-face 里的 data:application/font-ttf;base64,... 内嵌字体。"""
    import base64

    if not u.startswith("data:") or "," not in u:
        return b""
    head, payload = u.split(",", 1)
    try:
        if "base64" in head.lower():
            payload = payload.strip()
            payload += "=" * (-len(payload) % 4)
            raw = base64.b64decode(payload)
        else:
            from urllib.parse import unquote_to_bytes

            raw = unquote_to_bytes(payload)
    except Exception:  # noqa: BLE001
        return b""
    return raw if len(raw) > 512 else b""


def _frame_ctxs(player) -> list[int]:
    """遍历所有 frame 的 isolated world contextId（顶层拿不到字体时兜底）。"""
    out: list[int] = []
    try:
        tree = player._call("Page.getFrameTree", {}, 8).get("result", {}).get("frameTree", {})
        frames: list[dict] = []

        def collect(node):
            frames.append(node.get("frame", {}))
            for ch in node.get("childFrames", []) or []:
                collect(ch)

        if tree:
            collect(tree)
        for fr in frames:
            fid = fr.get("id")
            if not fid:
                continue
            r = player._call("Page.createIsolatedWorld",
                             {"frameId": fid, "grantUniveralAccess": True}, 6)
            cid = (r.get("result") or {}).get("executionContextId")
            if cid:
                out.append(int(cid))
    except Exception:  # noqa: BLE001
        pass
    return out


def fetch_from_page(player, session=None, ctx: int | None = None) -> bytes:
    """从当前页面拿到混淆字体字节（优先 CDP 抓，失败退回 requests）。

    ctx 非空时直接在该测验 iframe 里找 @font-face；为空时先查顶层，
    拿不到再遍历所有子 frame（章节页的字体常常只在 doHomeWorkNew iframe 里）。
    """
    try:
        raw = player.eval_in_ctx(ctx, JS_FONT_URLS, 15) if ctx else player._eval(JS_FONT_URLS, 15)
        urls = json.loads(raw) if raw else []
    except Exception:  # noqa: BLE001
        urls = []
    if not urls and not ctx:
        for c in _frame_ctxs(player)[:12]:
            try:
                raw = player.eval_in_ctx(c, JS_FONT_URLS, 8)
                got = json.loads(raw) if raw else []
            except Exception:  # noqa: BLE001
                continue
            if got:
                urls = got
                ctx = c
                break
    if not urls:
        return b""
    for u in urls:
        if u.startswith("data:"):
            raw_font = _data_uri_bytes(u)
            if raw_font:
                return raw_font
            continue
        if not re.search(r"\.(woff2?|ttf|otf)(\?|$)", u, re.I):
            continue
        try:
            js = f"({JS_FETCH_B64})({json.dumps(u)})"
            expr = f"(async()=>{js})()"
            raw = player.eval_in_ctx(ctx, expr, 25) if ctx else player._eval(expr, 25)
            data = json.loads(raw) if raw else {}
            if data.get("ok") and data.get("b64"):
                import base64

                return base64.b64decode(data["b64"])
        except Exception:  # noqa: BLE001
            pass
        if session is not None:
            try:
                r = session.get(u, referer=u)
                if r.status_code == 200 and len(r.content or b"") > 1024:
                    return r.content
            except Exception:  # noqa: BLE001
                pass
    return b""


def ensure_mapping(player, session=None, text: str = "", ctx: int | None = None) -> dict[str, str]:
    """拿当前页面的字体并建映射（失败返回空字典）。"""
    raw = fetch_from_page(player, session, ctx)
    if not raw:
        log.info("页面里没有发现 font-cxsecret 混淆字体")
        return {}
    mp = mapping_for(raw, text)
    if mp:
        log.info("字体反混淆：%d 个混淆字形已还原（内嵌字体 %d 字节）", len(mp), len(raw))
    else:
        log.warning("字体反混淆失败：字形没能匹配到标准汉字（%d 字节）", len(raw))
    return mp
