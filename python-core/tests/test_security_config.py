"""安全评估报告 M-01 的 Python 侧兜底回归（不联网）。"""
import os
import unittest

from superstar.config import VisionCfg, _vision_url_allowed


class SecurityConfigTest(unittest.TestCase):
    def test_vision_private_and_metadata_urls_are_blocked(self):
        self.assertFalse(_vision_url_allowed("http://127.0.0.1:8000/v1"))
        self.assertFalse(_vision_url_allowed("http://169.254.169.254/latest/meta-data"))
        self.assertFalse(_vision_url_allowed("file:///etc/passwd"))
        cfg = VisionCfg(base_url="http://127.0.0.1:8000/v1", model="m", api_key="k")
        self.assertFalse(cfg.usable)

    def test_vision_public_ip_allowed_and_admin_allowlist_works(self):
        self.assertTrue(_vision_url_allowed("http://8.8.8.8/v1"))
        old = os.environ.get("SUPERSTAR_VISION_ALLOWED_HOSTS")
        os.environ["SUPERSTAR_VISION_ALLOWED_HOSTS"] = "127.0.0.1"
        try:
            self.assertTrue(_vision_url_allowed("http://127.0.0.1:8000/v1"))
        finally:
            if old is None:
                os.environ.pop("SUPERSTAR_VISION_ALLOWED_HOSTS", None)
            else:
                os.environ["SUPERSTAR_VISION_ALLOWED_HOSTS"] = old


if __name__ == "__main__":
    unittest.main()
