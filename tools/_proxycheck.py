import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\runner.py")
s = p.read_text(encoding="utf-8")

if "_proxy_alive" not in s:
    helper = '''def _proxy_alive(proxy: str, timeout: float = 1.5) -> bool:
    """配置了代理但代理没开（比如 Clash 关了）时，直接返回 False，避免所有请求卡住。"""
    try:
        from urllib.parse import urlparse

        u = urlparse(proxy if "://" in proxy else f"http://{proxy}")
        host, port = u.hostname, u.port or (443 if u.scheme == "https" else 80)
        if not host:
            return False
        import socket

        with socket.create_connection((host, port), timeout=timeout):
            return True
    except Exception:  # noqa: BLE001
        return False


'''
    s = s.replace("class Runner", helper + "class Runner", 1)

    # 在 run() 开头做一次探活
    anchor = "    def run(self)"
    idx = s.find(anchor)
    assert idx > 0, "run anchor missing"
    # 找到 run 的 docstring 之后插入
    insert_at = s.find("\n", s.find('"""', s.find('"""', idx) + 3)) + 1
    code = '''        # 代理探活：Clash 关了就自动直连，避免所有请求挂到超时
        _proxy = (getattr(self.cfg.network, "proxy", "") or "").strip()
        if _proxy and not _proxy_alive(_proxy):
            log.warning("代理 %s 连不上（可能已关闭），本次改为直连", _proxy)
            self.cfg.network.proxy = ""
        elif _proxy:
            log.info("代理可用：%s", _proxy)

'''
    s = s[:insert_at] + code + s[insert_at:]
    p.write_text(s, encoding="utf-8")
    print("runner.py 加代理探活")
else:
    print("已存在")
