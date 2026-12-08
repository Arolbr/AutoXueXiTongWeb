import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\controller\FaceController.java")
s = p.read_text(encoding="utf-8")
old = 'Path d = Path.of(System.getProperty("user.dir"), "data", "face").toAbsolutePath();'
new = '''Path base = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        if (base.getFileName() != null && "backend".equalsIgnoreCase(base.getFileName().toString())) {
            base = base.getParent();          // 在 backend/ 下启动时，数据放到项目根目录
        }
        Path d = base.resolve("data").resolve("face");'''
if old in s:
    s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("已改：face 目录 = 项目根/data/face")
else:
    print("未找到锚点")
