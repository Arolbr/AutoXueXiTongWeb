import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\controller\FaceController.java")
s = p.read_text(encoding="utf-8")

start = s.index("        Path d = dir();")
end = s.index("        String rel = target.toString();")
new = '''        Path d = dir();
        String name = u.getCxUsername().replaceAll("[^0-9A-Za-z_]", "_");
        String orig = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String lower = orig.toLowerCase();

        // 统一入口：先落到临时文件，再交给 prep_face.py 生成 jpg + y4m 两份
        Path tmp = d.resolve(name + "_src" + (lower.endsWith(".y4m") ? ".y4m"
                : lower.endsWith(".png") ? ".png" : ".jpg")).toAbsolutePath();
        file.transferTo(tmp.toFile());

        Path base = d.resolve(name).toAbsolutePath();
        Path target = Path.of(base + ".y4m");
        Path jpg = Path.of(base + ".jpg");

        Path script = Path.of(superstarHome, "tools", "prep_face.py");
        if (!Files.exists(script)) {
            Files.deleteIfExists(tmp);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "缺少转换脚本: " + script);
        }
        Process proc = new ProcessBuilder(python, "-X", "utf8", script.toString(),
                tmp.toString(), base.toString())
                .redirectErrorStream(true).start();
        proc.waitFor(240, java.util.concurrent.TimeUnit.SECONDS);
        Files.deleteIfExists(tmp);

'''
s = s[:start] + new + s[end:]

# 校验两份都存在
s = s.replace('''        String rel = target.toString();''',
'''        if (!Files.exists(target) || !Files.exists(jpg)) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "生成失败：需要同时产出 .jpg 和 .y4m");
        }
        String rel = target.toString();''', 1)

p.write_text(s, encoding="utf-8")
print("FaceController 改为 prep_face.py 生成两份")
