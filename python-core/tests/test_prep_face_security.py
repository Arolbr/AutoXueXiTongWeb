import importlib.util
import tempfile
import unittest
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("prep_face", ROOT / "tools" / "prep_face.py")
prep_face = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(prep_face)


class PrepFaceSecurityTest(unittest.TestCase):
    def test_rejects_oversized_y4m_dimensions(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "huge.y4m"
            p.write_bytes(b"YUV4MPEG2 W9000 H5000 F30:1 C420jpeg\nFRAME\n")
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)

    def test_rejects_too_many_pixels_even_if_each_side_in_range(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "pixels.y4m"
            p.write_bytes(b"YUV4MPEG2 W3840 H2160 F30:1 C420jpeg\nFRAME\n")
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)

    def test_rejects_unsupported_chroma_and_truncated_frame(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "bad.y4m"
            p.write_bytes(b"YUV4MPEG2 W32 H32 F30:1 C444\nFRAME\n" + b"\x00" * 2000)
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)
            p.write_bytes(b"YUV4MPEG2 W32 H32 F30:1 C420jpeg\nFRAME\n" + b"\x00" * 100)
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)

    def test_rejects_bad_magic_and_extension(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "fake.png"
            p.write_bytes(b"not a png at all")
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)
            p = Path(td) / "x.txt"
            p.write_text("hello", encoding="utf-8")
            with self.assertRaises(SystemExit):
                prep_face.load_rgb(p)

    def test_accepts_valid_small_y4m_and_png(self):
        with tempfile.TemporaryDirectory() as td:
            w = h = 32
            y = bytes([128]) * (w * h)
            u = bytes([128]) * (w * h // 4)
            v = bytes([128]) * (w * h // 4)
            p = Path(td) / "ok.y4m"
            p.write_bytes(f"YUV4MPEG2 W{w} H{h} F30:1 Ip A1:1 C420jpeg\nFRAME\n".encode() + y + u + v)
            img = prep_face.load_rgb(p)
            self.assertEqual(img.size, (w, h))
            self.assertEqual(img.mode, "RGB")

            png = Path(td) / "ok.png"
            Image.new("RGB", (40, 30), (10, 20, 30)).save(png)
            img2 = prep_face.load_rgb(png)
            self.assertEqual(img2.size, (40, 30))


if __name__ == "__main__":
    unittest.main()
