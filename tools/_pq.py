import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")
s = s.replace("  pollQueue();", "  syncStatus();")
s = s.replace("pollQueue();", "syncStatus();")
p.write_text(s, encoding="utf-8")
print("剩余 pollQueue 已替换:", s.count("pollQueue"))
