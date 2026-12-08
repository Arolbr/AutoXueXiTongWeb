import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\api.py")
s = p.read_text(encoding="utf-8")

old = '''                        try:
                            from .captcha import solve

                            if solve(self.s, ref):'''
new = '''                        try:
                            import concurrent.futures as _cf

                            from .captcha import solve

                            log.info("验证码: 开始处理（最多等 90 秒）")
                            with _cf.ThreadPoolExecutor(max_workers=1) as _pool:
                                _fut = _pool.submit(solve, self.s, ref)
                                try:
                                    _ok = bool(_fut.result(timeout=90))
                                except _cf.TimeoutError:
                                    log.warning("验证码处理超时（>90s），放弃本轮")
                                    _ok = False
                            if _ok:'''
assert old in s, "api.py captcha anchor missing"
s = s.replace(old, new, 1)
p.write_text(s, encoding="utf-8")
print("api.py 验证码加 90s 超时")
