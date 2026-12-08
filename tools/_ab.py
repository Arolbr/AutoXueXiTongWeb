import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")
s = p.read_text(encoding="utf-8")

if "_API_BLOCKED: set[str]" not in s:
    anchor = "VIDEO_CHUNK = 15"
    assert anchor in s, "anchor missing"
    s = s.replace(anchor,
                  "_API_BLOCKED: set[str] = set()   # 接口上报被拒的课程，后续直接浏览器真播\n\n"
                  "VIDEO_CHUNK = 15", 1)
    p.write_text(s, encoding="utf-8")
    print("已定义 _API_BLOCKED")
else:
    print("已存在")
