"""按用户存人脸视频：DB 列 + 上传接口 + 任务启动传环境变量。

运行：R:\\python\\python.exe -X utf8 R:\\SuperStarWebService\\tools\\apply_face_store.py
"""
import pathlib

ROOT = pathlib.Path(r"R:\SuperStarWebService")
BE = ROOT / "backend/src/main/java/com/superstar/web"
RES = ROOT / "backend/src/main/resources"

# ---------------- 1) 实体 ----------------
p = BE / "entity/AppUser.java"
s = p.read_text(encoding="utf-8")
if "faceY4m" not in s:
    s = s.replace("    private String deviceId;",
                  "    private String deviceId;\n    /** 人脸假摄像头视频（Y4M）的相对路径，空=走人工 */\n    private String faceY4m;", 1)
    p.write_text(s, encoding="utf-8")
    print("AppUser + faceY4m")

# ---------------- 2) 迁移 + 建表脚本 ----------------
p = BE / "config/SchemaMigrator.java"
s = p.read_text(encoding="utf-8")
if "face_y4m" not in s:
    s = s.replace('new Col("app_user", "device_id", "ALTER TABLE app_user ADD COLUMN device_id VARCHAR(64)"),',
                  'new Col("app_user", "device_id", "ALTER TABLE app_user ADD COLUMN device_id VARCHAR(64)"),\n'
                  '            new Col("app_user", "face_y4m", "ALTER TABLE app_user ADD COLUMN face_y4m VARCHAR(255)"),', 1)
    p.write_text(s, encoding="utf-8")
    print("SchemaMigrator + face_y4m")

p = RES / "schema-mysql.sql"
s = p.read_text(encoding="utf-8")
if "face_y4m" not in s:
    s = s.replace("  device_id VARCHAR(64),", "  device_id VARCHAR(64),\n  face_y4m VARCHAR(255),", 1)
    p.write_text(s, encoding="utf-8")
    print("schema-mysql + face_y4m")

# ---------------- 3) 任务启动时传环境变量 ----------------
p = BE / "service/TaskService.java"
s = p.read_text(encoding="utf-8")
if "SUPERSTAR_FACE_Y4M" not in s:
    s = s.replace('''            pb.environment().put("SUPERSTAR_PROFILE", profileTag);''',
'''            pb.environment().put("SUPERSTAR_PROFILE", profileTag);
            // 人脸：该用户自己的 y4m，没有就不设（走人工）
            try {
                com.superstar.web.entity.AppUser fu = userMapperRef.selectById(task.getUserId());
                if (fu != null && fu.getFaceY4m() != null && !fu.getFaceY4m().isBlank()) {
                    pb.environment().put("SUPERSTAR_FACE_Y4M", fu.getFaceY4m());
                }
            } catch (Exception ignored) {
            }''', 1)
    p.write_text(s, encoding="utf-8")
    print("TaskService 传 SUPERSTAR_FACE_Y4M")

# ---------------- 4) 上传接口 ----------------
CTRL = '''package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 人脸视频（Y4M）：每个用户一份，上传图片会自动转码。 */
@RestController
@RequestMapping("/api/face")
public class FaceController {

    private final AppUserMapper userMapper;

    @Value("${superstar.home:R:/SuperStar}")
    private String superstarHome;

    @Value("${superstar.python:R:/python/python.exe}")
    private String python;

    public FaceController(AppUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    private Path dir() throws Exception {
        Path d = Path.of("data", "face");
        Files.createDirectories(d);
        return d;
    }

    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        String f = u.getFaceY4m();
        return Map.of("configured", f != null && !f.isBlank(), "path", f == null ? "" : f);
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file,
                                      HttpServletRequest req) throws Exception {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return save(u, file);
    }

    @DeleteMapping
    public Map<String, Object> clear(HttpServletRequest req) throws Exception {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u.getFaceY4m() != null && !u.getFaceY4m().isBlank()) {
            Files.deleteIfExists(Path.of(u.getFaceY4m()));
        }
        u.setFaceY4m(null);
        userMapper.updateById(u);
        return Map.of("ok", true);
    }

    /** 供管理端复用：把文件存成 <账号>.y4m 并写库。 */
    public Map<String, Object> save(AppUser u, MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件为空");
        }
        Path d = dir();
        String name = u.getCxUsername().replaceAll("[^0-9A-Za-z_]", "_");
        String orig = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String lower = orig.toLowerCase();

        Path target = d.resolve(name + ".y4m").toAbsolutePath();
        if (lower.endsWith(".y4m")) {
            file.transferTo(target.toFile());
        } else {
            // 图片/视频 -> 调 python 转码
            Path tmp = d.resolve(name + "_src" + (lower.endsWith(".png") ? ".png" : ".jpg"));
            file.transferTo(tmp.toFile());
            Path script = Path.of(superstarHome, "tools", "make_face_y4m.py");
            if (!Files.exists(script)) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "缺少转换脚本: " + script);
            }
            Process p = new ProcessBuilder(python, "-X", "utf8", script.toString(),
                    tmp.toString(), target.toString())
                    .redirectErrorStream(true).start();
            p.waitFor(180, java.util.concurrent.TimeUnit.SECONDS);
            Files.deleteIfExists(tmp);
            if (!Files.exists(target) || Files.size(target) < 1024) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "转换失败");
            }
        }

        String rel = target.toString();
        u.setFaceY4m(rel);
        userMapper.updateById(u);
        return Map.of("ok", true, "path", rel,
                "sizeMB", Math.round(Files.size(target) / 1024.0 / 1024.0 * 10) / 10.0);
    }
}
'''
(BE / "controller" / "FaceController.java").write_text(CTRL, encoding="utf-8")
print("write FaceController")

# ---------------- 5) python 侧优先读环境变量 ----------------
p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")
if "SUPERSTAR_FACE_Y4M" not in s:
    s = s.replace('_y4m = (getattr(getattr(self.cfg, "face", None), "y4m", "") or "").strip()',
                  '_y4m = (os.environ.get("SUPERSTAR_FACE_Y4M")\n'
                  '                or (getattr(getattr(self.cfg, "face", None), "y4m", "") or "")).strip()', 1)
    p.write_text(s, encoding="utf-8")
    print("browser.py 优先读环境变量")
