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
    @Value("${superstar.home:R:/SuperStar}")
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
        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridge);
        pb.environment().put("SUPERSTAR_HOME", home);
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
                err.put("ok", false).put("error", "登录进程异常退出");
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

    public JsonNode status(String id) {
        Session s = sessions.get(id);
        if (s == null) return json.createObjectNode().put("ok", false).put("error", "会话不存在");
        if (s.result != null) return s.result;
        return json.createObjectNode().put("ok", false).put("pending", true);
    }

    public void close(String id) {
        Session s = sessions.remove(id);
        if (s != null) {
            try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
        }
    }
}
