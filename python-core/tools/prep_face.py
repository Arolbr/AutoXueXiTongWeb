"""人脸素材：输出 <base>.jpg 与 <base>.y4m（给 Chrome 假摄像头用）。

针对"假摄像头成功率"做的优化：
  * 640x480 / 30fps（贴近真实摄像头常见规格，避免被识别为异常设备）
  * 缓速推近 + 轻微横移 + 亮度呼吸（避免"完全静止帧"被判静态图）
  * C420jpeg 色彩格式（Chrome 兼容性最好）

输入安全检查（防止畸形 Y4M/超大图拖垮内存和 CPU）：
  * 只接受 jpg/png/webp 图片或 y4m 视频；
  * 限制输入文件大小、图像宽高与总像素、Y4M 宽高与总像素；
  * Y4M 必须是合法 YUV4MPEG2 头、C420 系列格式、带 FRAME 标记、帧数据长度完整。

用法：
    python prep_face.py <输入图片/y4m> <输出基名>
"""
from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
from PIL import Image

W, H = 640, 480
FPS = 30
SECONDS = 6

MAX_INPUT_FILE_BYTES = 90 * 1024 * 1024
MAX_IMAGE_FILE_BYTES = 24 * 1024 * 1024
MAX_Y4M_FILE_BYTES = 90 * 1024 * 1024
MAX_IMAGE_SIDE = 8192
MAX_IMAGE_PIXELS = 20_000_000
MAX_Y4M_W, MAX_Y4M_H = 3840, 2160
MAX_Y4M_PIXELS = 8_000_000
MIN_SIDE = 16
MAX_HEADER_BYTES = 2048
ALLOWED_CHROMA = {"C420", "C420jpeg", "C420mpeg2", "C420paldv", "C420p"}
ALLOWED_IMAGE_FORMATS = {"JPEG", "PNG", "WEBP"}
# Pillow 自带的解压炸弹保护也收紧到我们的上限
Image.MAX_IMAGE_PIXELS = MAX_IMAGE_PIXELS


def _fail(msg: str) -> None:
    raise SystemExit(msg)


def _parse_positive_int(tok: str, name: str, lo: int, hi: int) -> int:
    if len(tok) < 2 or not tok[1:].isdigit():
        _fail(f"y4m 头缺少有效的 {name}")
    try:
        val = int(tok[1:])
    except ValueError:
        _fail(f"y4m 头的 {name} 无效")
    if val < lo or val > hi:
        _fail(f"y4m 的 {name}={val} 超出允许范围 {lo}..{hi}")
    return val


def load_rgb(src: Path) -> Image.Image:
    try:
        st = src.stat()
    except OSError:
        _fail("输入文件不存在或无法读取")
    if not src.is_file() or st.st_size <= 0:
        _fail("输入文件为空或不是普通文件")
    if st.st_size > MAX_INPUT_FILE_BYTES:
        _fail(f"输入文件过大（上限 {MAX_INPUT_FILE_BYTES // 1024 // 1024}MB）")

    suffix = src.suffix.lower()
    if suffix == ".y4m":
        if st.st_size > MAX_Y4M_FILE_BYTES:
            _fail(f"y4m 文件过大（上限 {MAX_Y4M_FILE_BYTES // 1024 // 1024}MB）")
        try:
            with src.open("rb") as f:
                header_raw = f.readline(MAX_HEADER_BYTES + 1)
                if not header_raw.endswith(b"\n") or len(header_raw) > MAX_HEADER_BYTES:
                    _fail("y4m 文件头过长或缺少换行")
                try:
                    header = header_raw.decode("ascii")
                except UnicodeDecodeError:
                    _fail("y4m 文件头不是合法 ASCII")
                tokens = header.split()
                if not tokens or tokens[0] != "YUV4MPEG2":
                    _fail("不是合法的 y4m 文件（缺少 YUV4MPEG2 头）")
                w = h = 0
                chroma = "C420jpeg"
                for tok in tokens[1:]:
                    if tok.startswith("W"):
                        w = _parse_positive_int(tok, "W", MIN_SIDE, MAX_Y4M_W)
                    elif tok.startswith("H"):
                        h = _parse_positive_int(tok, "H", MIN_SIDE, MAX_Y4M_H)
                    elif tok.startswith("C"):
                        chroma = tok
                if w <= 0 or h <= 0:
                    _fail("y4m 文件头缺少宽度或高度")
                if w % 2 or h % 2:
                    _fail("y4m 宽高必须为偶数（C420）")
                if w * h > MAX_Y4M_PIXELS:
                    _fail("y4m 总像素数超出上限")
                if chroma not in ALLOWED_CHROMA:
                    _fail("仅支持 C420 系列 y4m 视频")

                frame_raw = f.readline(64)
                if not frame_raw.endswith(b"\n") or not frame_raw.startswith(b"FRAME"):
                    _fail("y4m 缺少 FRAME 帧标记")
                frame_size = w * h * 3 // 2
                remaining = st.st_size - f.tell()
                if remaining < frame_size:
                    _fail("y4m 帧数据不完整")
                y = f.read(w * h)
                if len(y) != w * h:
                    _fail("y4m Y 平面数据不完整")
        except SystemExit:
            raise
        except Exception:
            _fail("y4m 文件格式异常")
        try:
            return Image.frombytes("L", (w, h), y).convert("RGB")
        except Exception:
            _fail("y4m 图像解码失败")

    if suffix not in {".jpg", ".jpeg", ".png", ".webp"}:
        _fail("仅支持 jpg / png / webp 图片或 y4m 视频")
    if st.st_size > MAX_IMAGE_FILE_BYTES:
        _fail(f"图片文件过大（上限 {MAX_IMAGE_FILE_BYTES // 1024 // 1024}MB）")
    try:
        with Image.open(src) as im:
            if im.format not in ALLOWED_IMAGE_FORMATS:
                _fail("图片格式不受支持（仅 jpg/png/webp）")
            iw, ih = im.size
            if iw < MIN_SIDE or ih < MIN_SIDE or iw > MAX_IMAGE_SIDE or ih > MAX_IMAGE_SIDE:
                _fail("图片宽高超出允许范围")
            if iw * ih > MAX_IMAGE_PIXELS:
                _fail("图片总像素数超出上限")
            im.load()
            return im.convert("RGB").copy()
    except SystemExit:
        raise
    except Exception:
        _fail("图片内容无效或无法解码")


def fit(img: Image.Image) -> Image.Image:
    iw, ih = img.size
    want = W / H
    if iw / ih > want:
        nw = int(ih * want)
        return img.crop(((iw - nw) // 2, 0, (iw + nw) // 2, ih))
    nh = int(iw / want)
    return img.crop((0, (ih - nh) // 2, iw, (ih + nh) // 2))


def frame(img: Image.Image, t: float, total: int) -> bytes:
    """t ∈ [0,1)：缓慢推近 + 横移 + 亮度呼吸。"""
    zoom = 1.0 + 0.05 * (0.5 - 0.5 * np.cos(2 * np.pi * t))
    dx = int(6 * np.sin(2 * np.pi * t))
    w, h = int(W * zoom), int(H * zoom)
    im = img.resize((w, h), Image.LANCZOS)
    left = (w - W) // 2 + dx
    top = (h - H) // 2
    im = im.crop((left, top, left + W, top + H))

    arr = np.asarray(im, dtype=np.float32)
    flick = 1.0 + 0.012 * np.sin(2 * np.pi * 2 * t)     # 亮度轻微起伏
    arr = np.clip(arr * flick, 0, 255)

    r, g, b = arr[..., 0], arr[..., 1], arr[..., 2]
    y = 0.299 * r + 0.587 * g + 0.114 * b
    u = -0.169 * r - 0.331 * g + 0.500 * b + 128
    v = 0.500 * r - 0.419 * g - 0.081 * b + 128
    y = np.clip(y, 0, 255).astype(np.uint8)
    u = np.clip(u, 0, 255).astype(np.uint8)
    v = np.clip(v, 0, 255).astype(np.uint8)
    u2 = u.reshape(H // 2, 2, W // 2, 2).mean(axis=(1, 3)).astype(np.uint8)
    v2 = v.reshape(H // 2, 2, W // 2, 2).mean(axis=(1, 3)).astype(np.uint8)
    return y.tobytes() + u2.tobytes() + v2.tobytes()


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    src, base = Path(sys.argv[1]), Path(sys.argv[2]).with_suffix("")
    base.parent.mkdir(parents=True, exist_ok=True)

    img = fit(load_rgb(src))
    jpg = base.with_suffix(".jpg")
    img.save(jpg, format="JPEG", quality=92)

    total = FPS * SECONDS
    y4m = base.with_suffix(".y4m")
    with y4m.open("wb") as f:
        f.write(f"YUV4MPEG2 W{W} H{H} F{FPS}:1 Ip A1:1 C420jpeg\n".encode())
        for i in range(total):
            f.write(b"FRAME\n")
            f.write(frame(img, i / total, total))

    print(f"jpg: {jpg} ({jpg.stat().st_size // 1024} KB)")
    print(f"y4m: {y4m} ({y4m.stat().st_size / 1024 / 1024:.1f} MB, {W}x{H}@{FPS}fps)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
