import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\login.py")
s = p.read_text(encoding="utf-8")

old = '''                    hint = self._result_text() or self.last_reason
                    fails.append(f"{fn.__name__} 未拿到有效会话" + (f"（{hint}）" if hint else ""))
                    log.warning("%s 未拿到有效会话（%s）", fn.__name__, hint or "学习通无返回内容")'''

new = '''                    hint = self._result_text() or self.last_reason
                    # 兜底：密码已通过、cookie 也拿到了，只是校验页没解析成功 → 按成功处理
                    try:
                        ck = getattr(self.s, "s", None)
                        names = set(ck.cookies.keys()) if ck is not None else set()
                        if "_uid" in names:
                            self.s.save_cookies()
                            log.warning("校验页异常，但已拿到登录 cookie（_uid=%s），按成功处理",
                                        ck.cookies.get("_uid"))
                            return self.result
                    except Exception:  # noqa: BLE001
                        pass
                    fails.append(f"{fn.__name__} 未拿到有效会话" + (f"（{hint}）" if hint else ""))
                    log.warning("%s 未拿到有效会话（%s）", fn.__name__, hint or "学习通无返回内容")'''

assert old in s, "anchor missing"
s = s.replace(old, new, 1)
p.write_text(s, encoding="utf-8")
print("login.py 加 cookie 兜底")
