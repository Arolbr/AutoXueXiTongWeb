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
import java.util.List;
import java.util.Map;

/** 拉取当前账号“进行中的课程”，给前端做多选下拉。 */
@Service
public class CourseService {

    private final ObjectMapper json = new ObjectMapper();
    private final CookieVault cookieVault;

    public CourseService(CookieVault cookieVault) {
        this.cookieVault = cookieVault;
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
                        return out;
                    }
                }
            }
        } finally {
            p.destroyForcibly();
        }
        return List.of();
    }
}
