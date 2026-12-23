package com.superstar.web.controller;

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

    @Value("${superstar.home:./python-core}")
    private String superstarHome;

    @Value("${superstar.python:python}")
    private String python;

    /** 人脸自动核验暂停开关（默认 false）：上传入口暂时关闭，旧文件也不会被任务启用 */
    @Value("${superstar.face-auto-enabled:false}")
    private boolean faceAutoEnabled;

    public FaceController(AppUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    private Path dir() throws Exception {
        Path base = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        if (base.getFileName() != null && "backend".equalsIgnoreCase(base.getFileName().toString())) {
            base = base.getParent();          // 在 backend/ 下启动时，数据放到项目根目录
        }
        Path d = base.resolve("data").resolve("face");
        Files.createDirectories(d);
        return d;
    }

    /** 上传太大时给一句人话，而不是 500 堆栈。 */
    @org.springframework.web.bind.annotation.ExceptionHandler(
            org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public Map<String, Object> tooLarge(Exception e) {
        return Map.of("ok", false,
                "error", "文件太大（上限 80MB）。照片一般 1~5MB 就够，建议先压缩或直接传 .y4m");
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
        if (!faceAutoEnabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "因为部分原因, 人脸自动核验功能暂停使用, 需要人脸核验的课程请自行处理");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件为空");
        }
        Path d = dir();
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

        if (!Files.exists(target) || !Files.exists(jpg)) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "生成失败：需要同时产出 .jpg 和 .y4m");
        }
        String rel = target.toString();
        u.setFaceY4m(rel);
        userMapper.updateById(u);
        return Map.of("ok", true, "path", rel,
                "sizeMB", Math.round(Files.size(target) / 1024.0 / 1024.0 * 10) / 10.0);
    }
}
