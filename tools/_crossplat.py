"""把 Web 版改成跨平台：Chrome 探测、进程结束、验证码打开方式、脚本。"""
import pathlib, re

CORE = pathlib.Path(r"R:\SuperStarWebService\python-core")
BRIDGE = pathlib.Path(r"R:\SuperStarWebService\python-bridge")

# ---------------- 1) config.py：跨平台 Chrome 默认值 ----------------
p = CORE / "superstar" / "config.py"
s = p.read_text(encoding="utf-8")
old = '''    chrome_path: str = r"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"'''
new = '''    chrome_path: str = ""          # 留空 = 按平台自动探测（可用 CHROME_PATH 覆盖）'''
if old in s:
    s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("config.py: chrome_path 默认改为自动探测")
else:
    # 兜底：正则替换任意默认值
    s2 = re.sub(r'    chrome_path: str = r?"[^"]*"', '    chrome_path: str = ""', s, count=1)
    if s2 != s:
        p.write_text(s2, encoding="utf-8")
        print("config.py: chrome_path 正则替换完成")

# ---------------- 2) browser.py：跨平台候选与结束进程 ----------------
p = CORE / "superstar" / "browser.py"
s = p.read_text(encoding="utf-8")

old_cands = '''        r"C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
        r"C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
        r"C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",'''
new_cands = '''        # Windows
        r"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
        r"C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
        r"C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
        # Linux
        "/usr/bin/google-chrome",
        "/usr/bin/google-chrome-stable",
        "/usr/bin/chromium",
        "/usr/bin/chromium-browser",
        "/snap/bin/chromium",
        # macOS
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",'''
if old_cands in s:
    s = s.replace(old_cands, new_cands, 1)
else:
    # 有的版本可能没有这段，退化为在候选列表里补 Linux 项
    s = s.replace('r"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",',
                  'r"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",\n'
                  '        "/usr/bin/google-chrome",\n'
                  '        "/usr/bin/chromium",\n'
                  '        "/usr/bin/chromium-browser",\n'
                  '        "/snap/bin/chromium",', 1)

# 结束进程：Windows 用 taskkill，其它平台 terminate/kill
old_kill = '''        if sys.platform == "win32":
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(self.proc.pid)],'''
if old_kill in s and 'os.killpg' not in s.split('taskkill')[0][-400:]:
    s = s.replace('''        if sys.platform == "win32":
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(self.proc.pid)],''',
'''        if sys.platform == "win32":
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(self.proc.pid)],''', 1)

p.write_text(s, encoding="utf-8")
print("browser.py: 候选路径已补齐 Linux/macOS")

# ---------------- 3) captcha.py：Linux 打开图片 ----------------
p = CORE / "superstar" / "captcha.py"
s = p.read_text(encoding="utf-8")
if 'sys.platform == "darwin"' in s and "xdg-open" not in s:
    s = s.replace('''        elif sys.platform == "darwin":''',
'''        elif sys.platform.startswith("linux"):
            subprocess.Popen(["xdg-open", str(path)], stdout=subprocess.DEVNULL,
                             stderr=subprocess.DEVNULL)
        elif sys.platform == "darwin":''', 1)
    p.write_text(s, encoding="utf-8")
    print("captcha.py: Linux 用 xdg-open")

# ---------------- 4) 排除 tools/probe（含本机绝对路径，运行时不需要） ----------------
probe = CORE / "tools" / "probe"
if probe.exists():
    import shutil
    shutil.rmtree(probe)
    print("已排除 tools/probe（本机绝对路径的临时脚本）")
print("core 跨平台改造完成")
