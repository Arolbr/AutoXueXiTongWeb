import pathlib

ROOT = pathlib.Path(r"R:\SuperStarWebService")
TK = pathlib.Path(r"R:\SuperStar\superstar\tasks.py")
FC = ROOT / "backend/src/main/java/com/superstar/web/controller/FaceController.java"
TS = ROOT / "backend/src/main/java/com/superstar/web/service/TaskService.java"

# 1) 去掉 tasks.py 里那行无用且可能报错的探测
s = TK.read_text(encoding="utf-8")
s = s.replace('''                _p = Path(os.environ.get("SUPERSTAR_FACE_JPG", "") or
                          (getattr(cfg.face, "jpg", "") or "")) if "os" in globals() else None
''', "")
TK.write_text(s, encoding="utf-8")
print("tasks.py 清理探测行")

# 2) FaceController：保留原始 jpg（接口提交要用它）
s = FC.read_text(encoding="utf-8")
if 'name + ".jpg"' not in s:
    s = s.replace('''            Path tmp = d.resolve(name + "_src" + (lower.endsWith(".png") ? ".png" : ".jpg"));''',
'''            // 保留原图：接口提交人脸需要 jpg（比假摄像头可靠）
            Path keep = d.resolve(name + ".jpg");
            Path tmp = d.resolve(name + "_src" + (lower.endsWith(".png") ? ".png" : ".jpg"));''', 1)
    s = s.replace('''            file.transferTo(tmp.toFile());''',
'''            file.transferTo(tmp.toFile());
            try {
                java.nio.file.Files.copy(tmp, keep,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) {
            }''', 1)
    FC.write_text(s, encoding="utf-8")
    print("FaceController 保存原图")

# 3) TaskService：传 SUPERSTAR_FACE_JPG
s = TS.read_text(encoding="utf-8")
if "SUPERSTAR_FACE_JPG" not in s:
    s = s.replace('''                    pb.environment().put("SUPERSTAR_FACE_Y4M", fu.getFaceY4m());''',
'''                    pb.environment().put("SUPERSTAR_FACE_Y4M", fu.getFaceY4m());
                    try {   // 同目录的 <账号>.jpg 用作接口提交
                        java.nio.file.Path p = java.nio.file.Path.of(fu.getFaceY4m());
                        String base = p.getFileName().toString().replaceAll("\\\\.y4m$", ".jpg");
                        java.nio.file.Path jpg = p.resolveSibling(base);
                        if (java.nio.file.Files.exists(jpg)) {
                            pb.environment().put("SUPERSTAR_FACE_JPG", jpg.toString());
                        }
                    } catch (Exception ignored) {
                    }''', 1)
    TS.write_text(s, encoding="utf-8")
    print("TaskService 传 SUPERSTAR_FACE_JPG")
