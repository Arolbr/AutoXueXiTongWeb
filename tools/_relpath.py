"""把 Web 服务版改成相对路径，并把核心复制一份给它专用。"""
import pathlib, shutil, os, re, json

WEB = pathlib.Path(r"R:\SuperStarWebService")
CORE_SRC = pathlib.Path(r"R:\SuperStar")
CORE_DST = WEB / "python-core"

# ---------------- 1) 复制核心（排除运行时数据） ----------------
EXCLUDE_DIRS = {"__pycache__", ".git", "data", ".idea", ".pytest_cache", "build", "dist"}
EXCLUDE_FILES = {"config.ini", "cookies.json"}

if CORE_DST.exists():
    shutil.rmtree(CORE_DST)
shutil.copytree(
    CORE_SRC, CORE_DST,
    ignore=lambda d, names: [n for n in names
                             if n in EXCLUDE_DIRS or n in EXCLUDE_FILES or n.endswith(".pyc")],
)
files = sum(1 for _ in CORE_DST.rglob("*") if _.is_file())
print(f"核心已复制到 python-core：{files} 个文件")

# ---------------- 2) application.yml 改相对路径 ----------------
yml = WEB / "backend/src/main/resources/application.yml"
s = yml.read_text(encoding="utf-8")
s = s.replace("""superstar:
  home: R:/SuperStar
  python: R:/python/python.exe
  bridge: R:/SuperStarWebService/python-bridge/bridge.py""",
"""superstar:
  # 全部改为相对路径（相对于程序启动目录），也支持环境变量覆盖：
  #   SUPERSTAR_HOME / SUPERSTAR_PYTHON / SUPERSTAR_BRIDGE
  home: ${SUPERSTAR_HOME:./python-core}
  python: ${SUPERSTAR_PYTHON:python}
  bridge: ${SUPERSTAR_BRIDGE:./python-bridge/bridge.py}""")
yml.write_text(s, encoding="utf-8")
print("application.yml 已改为相对路径")

# ---------------- 3) Java 默认值改相对路径 ----------------
java_fix = {
    '${superstar.home:R:/SuperStar}': '${superstar.home:./python-core}',
    '${superstar.python:R:/python/python.exe}': '${superstar.python:python}',
}
changed = []
for p in (WEB / "backend/src/main/java").rglob("*.java"):
    s = p.read_text(encoding="utf-8")
    o = s
    for a, b in java_fix.items():
        s = s.replace(a, b)
    if s != o:
        p.write_text(s, encoding="utf-8")
        changed.append(p.name)
print("Java 默认路径已改:", ", ".join(changed) or "无")

# ---------------- 4) SUPERSTAR_HOME 传绝对路径给子进程 ----------------
ts = WEB / "backend/src/main/java/com/superstar/web/service/TaskService.java"
s = ts.read_text(encoding="utf-8")
if 'Path.of(superstarHome).toAbsolutePath()' not in s:
    s = s.replace('pb.environment().put("SUPERSTAR_HOME", superstarHome);',
                  'pb.environment().put("SUPERSTAR_HOME",\n                    java.nio.file.Path.of(superstarHome).toAbsolutePath().toString());')
    ts.write_text(s, encoding="utf-8")
    print("TaskService: SUPERSTAR_HOME 传绝对路径")

# ---------------- 5) mysql 脚本不再写死路径 ----------------
bat = WEB / "init-mysql.bat"
if bat.exists():
    s = bat.read_text(encoding="utf-8", errors="ignore")
    s = s.replace('set MYSQL_BIN=C:\\Program Files\\MySQL\\MySQL Server 8.0\\bin\\mysql.exe',
                  'set MYSQL_BIN=mysql')
    bat.write_text(s, encoding="utf-8")
    print("init-mysql.bat: 改用 PATH 中的 mysql")
print("done")
