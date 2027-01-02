package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 人脸视频（Y4M）：每个用户一份，上传图片会自动转码。 */
@RestController
@RequestMapping("/api/face")
public class FaceController {

    private static final Logger log = LoggerFactory.getLogger(FaceController.class);
    private static final long MAX_OUTPUT_Y4M_BYTES = 100L * 1024 * 1024;

    private final AppUserMapper userMapper;
    private final com.superstar.web.service.PublicRateLimiter rateLimiter;
    /** 全局限流：同时最多运行的转换进程数，防止多个上传把手机/服务器 CPU、内存吃满。 */
    private final Semaphore convertSlots;
    /** 同一用户同一时间只允许一个上传转换任务。 */
    private final ConcurrentHashMap<Long, ReentrantLock> userLocks = new ConcurrentHashMap<>();

    @Value("${superstar.home:./python-core}")
    private String superstarHome;

    @Value("${superstar.python:python}")
    private String python;

    /** 人脸自动核验暂停开关（默认 false）：上传入口暂时关闭，旧文件也不会被任务启用 */
    @Value("${superstar.face-auto-enabled:false}")
    private boolean faceAutoEnabled;

    @Value("${superstar.face-timeout-seconds:240}")
    private long timeoutSeconds = 240;

    @Value("${superstar.face-max-image-mb:12}")
    private long maxImageMb = 12;

    @Value("${superstar.face-max-y4m-mb:80}")
    private long maxY4mMb = 80;

    public FaceController(AppUserMapper userMapper,
                          com.superstar.web.service.PublicRateLimiter rateLimiter,
                          @Value("${superstar.face-max-concurrent:2}") int maxConcurrent) {
        this.userMapper = userMapper;
        this.rateLimiter = rateLimiter;
        this.convertSlots = new Semaphore(Math.max(1, Math.min(maxConcurrent, 8)), true);
    }

    private Path dir() throws Exception {
        Path base = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        if (base.getFileName() != null && "backend".equalsIgnoreCase(base.getFileName().toString())) {
            base = base.getParent();          // 在 backend/ 下启动时，数据放到项目根目录
        }
        Path d = base.resolve("data").resolve("face").normalize();
        Files.createDirectories(d);
        return d;
    }

    /** 上传太大时给一句人话，而不是 500 堆栈。 */
    @org.springframework.web.bind.annotation.ExceptionHandler(
            org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> tooLarge(Exception e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("ok", false,
                "error", "文件太大（单个上传文件上限 80MB）。照片一般 1~5MB 就够，建议先压缩或直接传 .y4m"));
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
            // 只允许删除 data/face 下的文件，避免数据库脏数据/路径穿越误删其它文件
            Path d = dir();
            Path stored = Path.of(u.getFaceY4m()).toAbsolutePath().normalize();
            if (stored.startsWith(d) && Files.isRegularFile(stored)) {
                Files.deleteIfExists(stored);
                String s = stored.toString();
                if (s.endsWith(".y4m")) {
                    Path jpg = Path.of(s.substring(0, s.length() - 4) + ".jpg").normalize();
                    if (jpg.startsWith(d)) Files.deleteIfExists(jpg);
                }
            }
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
        String orig = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String lower = orig.toLowerCase();
        String ext;
        if (lower.endsWith(".y4m")) ext = ".y4m";
        else if (lower.endsWith(".png")) ext = ".png";
        else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) ext = ".jpg";
        else if (lower.endsWith(".webp")) ext = ".webp";
        else throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "仅支持 jpg / png / webp 照片或 y4m 视频");

        long maxBytes = ((".y4m".equals(ext) ? maxY4mMb : maxImageMb)) * 1024L * 1024L;
        if (file.getSize() > maxBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    ".y4m".equals(ext) ? "y4m 文件不能超过 " + maxY4mMb + "MB"
                            : "照片不能超过 " + maxImageMb + "MB，请先压缩");
        }
        long uid = u.getId() != null ? u.getId() : (long) Math.abs(String.valueOf(u.getCxUsername()).hashCode());
        if (!rateLimiter.allow("rl:face:upload:user:" + uid, 3, 60_000L)) {
            log.warn("[security] face upload rate limited uid={}", uid);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "上传过于频繁，请一分钟后再试");
        }
        ReentrantLock lock = userLocks.computeIfAbsent(uid, k -> new ReentrantLock());
        if (!lock.tryLock()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "上一次人脸上传还在处理中，请稍候");
        }
        if (!convertSlots.tryAcquire()) {
            lock.unlock();
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "当前人脸转换任务较多，请稍后再试");
        }
        Path tmp = null;
        Path stagedBase = null;
        Path convLog = null;
        boolean success = false;
        try {
            Path d = dir();
            String name = String.valueOf(u.getCxUsername()).replaceAll("[^0-9A-Za-z_]", "_");
            if (name.isBlank()) name = "user_" + uid;
            String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            tmp = d.resolve(name + "_src_" + nonce + ext).toAbsolutePath().normalize();
            if (!tmp.startsWith(d)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法文件名");
            file.transferTo(tmp.toFile());
            if (!magicMatches(tmp, ext)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件内容与扩展名不匹配或格式不受支持");
            }

            Path script = Path.of(superstarHome, "tools", "prep_face.py").toAbsolutePath().normalize();
            if (!Files.exists(script)) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "缺少转换脚本");
            }
            stagedBase = d.resolve(name + "_conv_" + nonce).toAbsolutePath().normalize();
            convLog = d.resolve(name + "_conv_" + nonce + ".log").toAbsolutePath().normalize();
            ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", script.toString(),
                    tmp.toString(), stagedBase.toString());
            pb.redirectErrorStream(true);
            pb.redirectOutput(convLog.toFile());
            pb.directory(d.toFile());
            Process proc = pb.start();
            boolean finished = proc.waitFor(Math.max(10, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                killProcessTree(proc);
                log.warn("[security] face convert timeout uid={} limit={}s", uid, timeoutSeconds);
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "人脸素材转换超时，文件可能过大或格式异常");
            }
            if (proc.exitValue() != 0) {
                log.warn("face convert failed uid={} exit={} log={}", uid, proc.exitValue(), tail(convLog));
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "转换失败：文件格式不支持或内容异常");
            }
            Path stagedJpg = Path.of(stagedBase + ".jpg");
            Path stagedY4m = Path.of(stagedBase + ".y4m");
            if (!Files.isRegularFile(stagedJpg) || !Files.isRegularFile(stagedY4m)
                    || Files.size(stagedJpg) < 128 || Files.size(stagedY4m) < 1024
                    || Files.size(stagedY4m) > MAX_OUTPUT_Y4M_BYTES) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "转换输出异常，请更换文件重试");
            }

            Path base = d.resolve(name).toAbsolutePath().normalize();
            Path target = Path.of(base + ".y4m").normalize();
            Path jpg = Path.of(base + ".jpg").normalize();
            replace(stagedJpg, jpg);
            replace(stagedY4m, target);
            String rel = target.toString();
            u.setFaceY4m(rel);
            userMapper.updateById(u);
            success = true;
            return Map.of("ok", true, "path", rel,
                    "sizeMB", Math.round(Files.size(target) / 1024.0 / 1024.0 * 10) / 10.0);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.warn("face save failed uid={}: {}", uid, e.toString());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "人脸素材处理失败，请稍后重试");
        } finally {
            if (!success && stagedBase != null) {
                deleteQuietly(Path.of(stagedBase + ".jpg"));
                deleteQuietly(Path.of(stagedBase + ".y4m"));
            }
            if (tmp != null) deleteQuietly(tmp);
            if (convLog != null) deleteQuietly(convLog);
            convertSlots.release();
            lock.unlock();
            if (!lock.hasQueuedThreads()) userLocks.remove(uid, lock);
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean magicMatches(Path file, String ext) {
        byte[] head = new byte[16];
        try (InputStream in = Files.newInputStream(file)) {
            int n = in.readNBytes(head, 0, head.length);
            if (".y4m".equals(ext)) return n >= 9 && "YUV4MPEG2".equals(new String(head, 0, 9, StandardCharsets.US_ASCII));
            if (".png".equals(ext)) return n >= 8 && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                    && head[4] == 0x0D && head[5] == 0x0A && head[6] == 0x1A && head[7] == 0x0A;
            if (".jpg".equals(ext)) return n >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF;
            if (".webp".equals(ext)) return n >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P';
        } catch (IOException ignored) {
        }
        return false;
    }

    private static void killProcessTree(Process proc) {
        try {
            proc.descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
            if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                proc.descendants().forEach(ProcessHandle::destroyForcibly);
            }
        } catch (Exception ignored) {
            try { proc.destroyForcibly(); } catch (Exception ignored2) { }
        }
    }

    private static String tail(Path logFile) {
        try {
            String s = Files.readString(logFile, StandardCharsets.UTF_8);
            return s.length() <= 500 ? s : s.substring(s.length() - 500);
        } catch (Exception e) {
            return "";
        }
    }

    private static void deleteQuietly(Path p) {
        try { Files.deleteIfExists(p); } catch (Exception ignored) { }
    }
}
