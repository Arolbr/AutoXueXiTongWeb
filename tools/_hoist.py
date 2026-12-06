import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\ws.ts")
s = p.read_text(encoding="utf-8")

decl = "const MAX_RETRY = 5;   // 最多重连 5 次，之后停下等用户手动重试\n\n"
# 去掉原处声明
s = s.replace(decl, "", 1)
if "const MAX_RETRY" not in s:
    # 放到第一个 export 之前
    idx = s.find("export ")
    if idx < 0:
        idx = 0
    s = s[:idx] + "const MAX_RETRY = 5;   // 最多重连 5 次，之后停下等用户手动重试\n\n" + s[idx:]
p.write_text(s, encoding="utf-8")
print("MAX_RETRY 已置于顶部")
