import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\config.py")
s = p.read_text(encoding="utf-8")
s = s.replace("    max_minutes_per_course: int = 90",
              "    max_minutes_per_course: int = 0     # 0 = 不限制（默认）", 1)
s = s.replace('max_minutes_per_course=_as_int(r.get("max_minutes_per_course"), 90),',
              'max_minutes_per_course=_as_int(r.get("max_minutes_per_course"), 0),', 1)
p.write_text(s, encoding="utf-8")
print("config.py 默认改为 0")

p2 = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\service\SettingsSchema.java")
s2 = p2.read_text(encoding="utf-8")
s2 = s2.replace('"单课时间上限（分钟）", "number", 90, null', '"单课时间上限（分钟）", "number", 0, null', 1)
p2.write_text(s2, encoding="utf-8")
print("SettingsSchema 默认改为 0")
