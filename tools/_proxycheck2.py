import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\runner.py")
s = p.read_text(encoding="utf-8")

# 1) 删掉插在文件头的错误块
bad = '''        # 代理探活：Clash 关了就自动直连，避免所有请求挂到超时
        _proxy = (getattr(self.cfg.network, "proxy", "") or "").strip()
        if _proxy and not _proxy_alive(_proxy):
            log.warning("代理 %s 连不上（可能已关闭），本次改为直连", _proxy)
            self.cfg.network.proxy = ""
        elif _proxy:
            log.info("代理可用：%s", _proxy)

'''
if bad in s:
    s = s.replace(bad, "", 1)
    print("已移除文件头的错误插入")

# 2) 正确插到 run() 的方法体开头
anchor = '''    def run(self) -> RunReport:
        try:
            return self._run()'''
replacement = '''    def run(self) -> RunReport:
        # 代理探活：Clash 关了就自动直连，避免所有请求挂到超时
        _proxy = (getattr(self.cfg.network, "proxy", "") or "").strip()
        if _proxy:
            if _proxy_alive(_proxy):
                log.info("代理可用：%s", _proxy)
            else:
                log.warning("代理 %s 连不上（可能已关闭），本次改为直连", _proxy)
                self.cfg.network.proxy = ""
        try:
            return self._run()'''
assert anchor in s, "run anchor missing"
s = s.replace(anchor, replacement, 1)

p.write_text(s, encoding="utf-8")
print("run() 已插入代理探活")
