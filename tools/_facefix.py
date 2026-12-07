import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

broken = '''        if self.vcfg.headless:
            # 人脸核验：用假摄像头喂预置视频（Y4M），实现自动过人脸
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

        args.insert(1, "--headless=new")'''

fixed = '''        if self.vcfg.headless:
            args.insert(1, "--headless=new")

        # 人脸核验：用假摄像头喂预置视频（Y4M），实现自动过人脸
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
                log.warning("人脸视频不存在，退化为人工：%s", _p)'''

assert broken in s, "anchor not found"
s = s.replace(broken, fixed, 1)
p.write_text(s, encoding="utf-8")
print("缩进修复")
