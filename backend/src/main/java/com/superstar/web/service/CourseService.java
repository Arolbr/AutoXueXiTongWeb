package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.web.entity.AppUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;

/** 拉取当前账号“进行中的课程”，给前端做多选下拉。 */
@Service
public class CourseService {

    private final ObjectMapper json = new ObjectMapper();
    private final CookieVault cookieVault;
    private final PublicRateLimiter rateLimiter;
    private final Semaphore courseSlots;
    private final ConcurrentHashMap<Long, ReentrantLock> userLocks = new ConcurrentHashMap<>();

    public CourseService(CookieVault cookieVault, PublicRateLimiter rateLimiter,
                         @Value("${superstar.courses-max-concurrent:2}") int maxConcurrent) {
        this.cookieVault = cookieVault;
        this.rateLimiter = rateLimiter;
        this.courseSlots = new Semaphore(Math.max(1, Math.min(maxConcurrent, 8)), true);
    }

    @Value("${superstar.python}")
    private String python;
    @Value("${superstar.bridge}")
    private String bridge;
    @Value("${superstar.home:./python-core}")
    private String home;

    /** 诊断用：把 bridge 的原始输出行返回给前端/curl。 */
    public java.util.List<String> debug(AppUser user) throws Exception {
        java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Path cookie = dir.resolve("cookies-" + user.getId() + ".json");
        var root = json.createObjectNode();
        root.put("_username", user.getCxUsername());
        root.set("cookies", cookieVault.open(user.getCxCookies()));
        java.nio.file.Files.writeString(cookie, root.toString());

        java.util.List<String> lines = new java.util.ArrayList<>();
        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridge);
        pb.environment().put("SUPERSTAR_HOME", home);
        Process p = pb.start();
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8))) {
            w.write(json.writeValueAsString(Map.of("cmd", "courses",
                    "cookie_file", cookie.toAbsolutePath().toString())));
            w.write("\n");
            w.flush();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                long deadline = System.currentTimeMillis() + 60_000;
                while (lines.size() < 60 && (line = r.readLine()) != null && System.currentTimeMillis() < deadline) {
                    lines.add(line);
                    if (line.contains("\"type\": \"courses\"") || line.contains("\"type\":\"courses\"")) break;
                }
            }
        } finally {
            p.destroyForcibly();
        }
        return lines;
    }

    public List<Map<String, String>> list(AppUser user) throws Exception {
        long uid = user.getId() != null ? user.getId()
                : (long) Math.abs(String.valueOf(user.getCxUsername()).hashCode());
        if (!rateLimiter.allow("rl:courses:user:" + uid, 6, 60_000L)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "刷新课程过于频繁，请稍后再试");
        }
        ReentrantLock lock = userLocks.computeIfAbsent(uid, k -> new ReentrantLock());
        if (!lock.tryLock()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "正在获取课程列表，请稍候");
        }
        if (!courseSlots.tryAcquire()) {
            lock.unlock();
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "课程查询任务较多，请稍后再试");
        }
        try {
            return listInternal(user);
        } finally {
            courseSlots.release();
            lock.unlock();
            if (!lock.hasQueuedThreads()) userLocks.remove(uid, lock);
        }
    }

    private List<Map<String, String>> listInternal(AppUser user) throws Exception {
        Path dir = Path.of("data", "cookies");
        Files.createDirectories(dir);
        Path cookie = dir.resolve("cookies-" + user.getId() + ".json");
        var root = json.createObjectNode();
        root.put("_username", user.getCxUsername());
        root.set("cookies", cookieVault.open(user.getCxCookies()));
        Files.writeString(cookie, root.toString());

        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridge);
        pb.environment().put("SUPERSTAR_HOME", home);
        Process p = pb.start();
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8))) {
            w.write(json.writeValueAsString(Map.of(
                    "cmd", "courses", "cookie_file", cookie.toAbsolutePath().toString())));
            w.write("\n");
            w.flush();

            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                long deadline = System.currentTimeMillis() + 60_000;
                while ((line = r.readLine()) != null && System.currentTimeMillis() < deadline) {
                    JsonNode node = json.readTree(line);
                    if ("courses".equals(node.path("type").asText())) {
                        List<Map<String, String>> out = new ArrayList<>();
                        node.path("items").forEach(it -> out.add(Map.of(
                                "key", it.path("key").asText(),
                                "title", it.path("title").asText(),
                                "pending", it.path("pending").asText(""))));
                        if (out.isEmpty() && node.hasNonNull("error")) {
                            throw new org.springframework.web.server.ResponseStatusException(
                                    org.springframework.http.HttpStatus.BAD_GATEWAY,
                                    "读取课程失败：" + node.path("error").asText());
                        }
                        return dedupeByCourse(out);
                    }
                }
            }
        } finally {
            p.destroyForcibly();
        }
        return List.of();
    }

    /**
     * 按课程 ID（key 冒号前的 courseId）合并同课多班级，只保留 clazzId 较大的较新班级。
     * 不同 courseId 即使同名也不合并（避免把“高等数学”和“高等数学2”误当同一门）；
     * 没有 “courseId:clazzId” 结构的旧格式 key 原样保留。
     */
    static List<Map<String, String>> dedupeByCourse(List<Map<String, String>> items) {
        Map<String, Map<String, String>> uniq = new LinkedHashMap<>();
        if (items == null) return new ArrayList<>();
        for (Map<String, String> it : items) {
            if (it == null) continue;
            String key = it.getOrDefault("key", "");
            int idx = key.indexOf(':');
            if (idx <= 0) {
                uniq.putIfAbsent("\u0000" + key, it);
                continue;
            }
            String courseId = key.substring(0, idx);
            String clazz = key.substring(idx + 1);
            Map<String, String> cur = uniq.get(courseId);
            if (cur == null) {
                uniq.put(courseId, it);
                continue;
            }
            String curKey = cur.getOrDefault("key", "");
            int ci = curKey.indexOf(':');
            String curClazz = ci >= 0 ? curKey.substring(ci + 1) : "";
            boolean newer;
            try {
                newer = Long.parseLong(clazz) > Long.parseLong(curClazz);
            } catch (Exception e) {
                newer = clazz.compareTo(curClazz) > 0;
            }
            if (newer) uniq.put(courseId, it);
        }
        return new ArrayList<>(uniq.values());
    }
}
