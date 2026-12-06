import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\style.css")
s = p.read_text(encoding="utf-8")
old = "th, td { padding: 10px 12px; text-align: left; font-size: 13px; border-bottom: 1px solid var(--line); }"
new = "th, td { padding: 10px 12px; text-align: left; font-size: 13px; border-bottom: 1px solid var(--line); vertical-align: middle; }"
if "vertical-align: middle" not in s.split("th, td")[1][:200]:
    s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("全局表格已垂直居中")
else:
    print("已存在，跳过")
