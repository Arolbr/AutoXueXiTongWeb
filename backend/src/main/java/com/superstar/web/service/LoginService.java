package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.ws.LoginSocket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 异步登录：立刻返回 loginId，验证码与结果走 WebSocket 推送。 */
@Service
public class LoginService {

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final LoginSocket socket;

    @Value("${superstar.python}")
    private String python;
    @Value("${superstar.bridge}")
    private String bridge;
    @Value("${superstar.home:./python-core}")
    private String home;

    public LoginService(LoginSocket socket) {
        this.socket = socket;
    }

    public static final class Session {
        public Process proc;
        public BufferedWriter stdin;
        public volatile JsonNode result;
        /** 结束时间（毫秒）。>0 表示这次登录已经出结果，可以被清理器回收。 */
        public volatile long finishedAt;
        /** 最后一行原始输出（非 JSON 或异常时用于定位） */
        public volatile String lastRaw;
    }

    private final java.util.concurrent.ScheduledExecutorService cleaner =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "login-cleaner");
                t.setDaemon(true);
                return t;
            });

    /**
     * 登录会话回收：前端失败后不会再调 /status，如果不清理，
     * 每次失败的登录都会在 sessions 里留一条（进程已销毁，但句柄和 Map 条目还在）。
     */
    @jakarta.annotation.PostConstruct
    public void startCleaner() {
        cleaner.scheduleAtFixedRate(() -> {
            long now = System.currentTimeMillis();
            sessions.entrySet().removeIf(e -> {
                Session s = e.getValue();
                if (s.finishedAt > 0 && now - s.finishedAt > 300_000) {
                    try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
                    return true;
                }
                // 兜底：进程已经不在、也没有结果的僵尸会话
                if (s.finishedAt == 0 && !s.proc.isAlive()) {
                    s.finishedAt = now;
                }
                return false;
            });
        }, 1, 1, java.util.concurrent.TimeUnit.MINUTES);
    }

    public String start(String username, String password) throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        // 相对路径一律按程序运行目录解析，并把子进程 stderr 并入 stdout，失败时能看见原因
        java.io.File base = new java.io.File(System.getProperty("user.dir"));
        java.io.File bridgeFile = new java.io.File(bridge);
        if (!bridgeFile.isAbsolute()) bridgeFile = new java.io.File(base, bridge);
        java.io.File homeDir = new java.io.File(home);
        if (!homeDir.isAbsolute()) homeDir = new java.io.File(base, home);

        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridgeFile.getAbsolutePath());
        pb.directory(base);
        pb.redirectErrorStream(true);
        pb.environment().put("SUPERSTAR_HOME", homeDir.getAbsolutePath());
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        Process p = pb.start();
        Session s = new Session();
        s.proc = p;
        s.stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        s.stdin.write(json.writeValueAsString(Map.of("cmd", "login",
                "username", username, "password", password)));
        s.stdin.write("\n");
        s.stdin.flush();
        sessions.put(id, s);
        Thread t = new Thread(() -> pump(id, s), "login-" + id);
        t.setDaemon(true);
        t.start();
        return id;
    }

    private void pump(String id, Session s) {
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(s.proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonNode node;
                try {
                    node = json.readTree(line);
                } catch (Exception e) {
                    s.lastRaw = line;          // 保留最后一行原文，便于排查
                    continue;
                }
                String type = node.path("type").asText("");
                if ("captcha".equals(type)) {
                    socket.broadcast(id, node.toString());
                } else if ("login".equals(type)) {
                    s.result = node;
                    socket.broadcast(id, node.toString());
                    return;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (s.result == null) {
                ObjectNode err = json.createObjectNode();
                err.put("ok", false).put("error", "登录进程异常退出"
                        + (s.lastRaw == null || s.lastRaw.isBlank()
                           ? "（无输出）" : "：" + s.lastRaw.substring(0, Math.min(300, s.lastRaw.length()))));
                s.result = err;
                socket.broadcast(id, err.toString());
            }
            s.finishedAt = System.currentTimeMillis();
            try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
        }
    }

    public boolean sendCaptcha(String id, String value) {
        Session s = sessions.get(id);
        if (s == null) return false;
        try {
            s.stdin.write(json.writeValueAsString(Map.of("cmd", "captcha", "value", value)));
            s.stdin.write("\n");
            s.stdin.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 登录成功后的结果缓存：会话被 close 后，前端再查一次也能拿到（避免"会话不存在"） */
    private final Map<String, JsonNode> finalResults = new ConcurrentHashMap<>();
    private final Map<String, Long> finalAt = new ConcurrentHashMap<>();

    /** 记录最终结果（含 token），供后续 status 重放，10 分钟后过期 */
    public void remember(String id, JsonNode result) {
        finalResults.put(id, result);
        finalAt.put(id, System.currentTimeMillis());
    }

    public JsonNode status(String id) {
        Session s = sessions.get(id);
        if (s == null) {
            JsonNode cached = finalResults.get(id);
            Long at = finalAt.get(id);
            if (cached != null && at != null && System.currentTimeMillis() - at < 600_000) {
                return cached;
            }
            return json.createObjectNode().put("ok", false).put("error", "会话不存在");
        }
        if (s.result != null) return s.result;
        return json.createObjectNode().put("ok", false).put("pending", true);
    }

    public void close(String id) {
        if (sessions.containsKey(id)) {   // 仅移除活会话，结果缓存保留
            finalResults.remove(id);
            finalAt.remove(id);
        }
        Session s = sessions.remove(id);
        if (s != null) {
            try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
        }
    }
}
