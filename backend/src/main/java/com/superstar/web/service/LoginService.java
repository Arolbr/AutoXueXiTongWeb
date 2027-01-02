package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.ws.LoginSocket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.security.MessageDigest;

/** 异步登录：立刻返回 loginId，验证码与结果走 WebSocket 推送。 */
@Service
public class LoginService {
    private static final Logger log = LoggerFactory.getLogger(LoginService.class);

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    /** 登录 WS 专用高熵短期票据：loginId 本身不再足以订阅登录事件流 */
    private final Map<String, String> wsTickets = new ConcurrentHashMap<>();
    private final Map<String, Long> wsTicketAt = new ConcurrentHashMap<>();
    private final LoginSocket socket;

    @Value("${superstar.python}")
    private String python;
    @Value("${superstar.bridge}")
    private String bridge;
    @Value("${superstar.home:./python-core}")
    private String home;
    @Value("${superstar.login-max-total:20}")
    private int maxTotalSessions = 20;
    @Value("${superstar.login-max-per-ip:4}")
    private int maxPerIpSessions = 4;
    @Value("${superstar.login-rate-per-minute:12}")
    private int maxStartsPerMinute = 12;
    @Value("${superstar.login-qr-max:3}")
    private int maxQrSessions = 3;
    @Value("${superstar.login-sms-max:8}")
    private int maxSmsSessions = 8;
    @Value("${superstar.login-qr-ttl-seconds:90}")
    private long qrTtlSeconds = 90;
    @Value("${superstar.login-sms-ttl-seconds:300}")
    private long smsTtlSeconds = 300;
    @Value("${superstar.login-password-ttl-seconds:180}")
    private long passwordTtlSeconds = 180;
    /** 来源 IP -> 最近 1 分钟登录启动时间（防刷进程） */
    private final Map<String, java.util.ArrayDeque<Long>> startsByIp = new ConcurrentHashMap<>();
    private final Object admissionLock = new Object();

    public LoginService(LoginSocket socket) {
        this.socket = socket;
    }

    public static final class Session {
        public Process proc;
        public BufferedWriter stdin;
        public volatile JsonNode result;
        /** password / sms / qr */
        public volatile String method = "password";
        public volatile String clientIp = "unknown";
        public volatile long startedAt = System.currentTimeMillis();
        /** 结束时间（毫秒）。>0 表示这次登录已经出结果，可以被清理器回收。 */
        public volatile long finishedAt;
        /** 最后一行原始输出（非 JSON 或异常时用于定位） */
        public volatile String lastRaw;
        /** 本次登录会话的短信发送时间，用于服务端限频（不信任前端倒计时） */
        public final java.util.ArrayDeque<Long> smsSends = new java.util.ArrayDeque<>();
        /** 短信验证码服务端校验次数与最小间隔（L-05） */
        public int smsVerifyAttempts = 0;
        public long smsNextVerifyAt = 0;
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
                // 按登录方式设置不同的最长存活时间：QR 轮询、短信等待、密码登录各有限额，避免僵尸进程长期占池
                if (s.finishedAt == 0 && now - s.startedAt > ttlMs(s.method)) {
                    try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
                    s.finishedAt = now;
                    ObjectNode err = json.createObjectNode();
                    err.put("ok", false).put("error", "qr".equals(s.method)
                            ? "二维码登录会话超时，请刷新二维码后重试"
                            : "登录会话超时，请重新获取验证码或刷新二维码");
                    s.result = err;
                    socket.broadcast(e.getKey(), err.toString());
                }
                return false;
            });
            // 重放缓存也有 10 分钟 TTL；顺手清理，避免长期运行后 Map 无限增长
            finalResults.entrySet().removeIf(e -> {
                Long at = finalAt.get(e.getKey());
                if (at != null && now - at > 600_000L) {
                    finalAt.remove(e.getKey());
                    finalMethods.remove(e.getKey());
                    return true;
                }
                return false;
            });
            wsTickets.entrySet().removeIf(e -> {
                Long at = wsTicketAt.get(e.getKey());
                boolean expired = at == null || now - at > 600_000L
                        || (!sessions.containsKey(e.getKey()) && !finalResults.containsKey(e.getKey()));
                if (expired) wsTicketAt.remove(e.getKey());
                return expired;
            });
            try { socket.cleanupCache(); } catch (Exception ignored) {}
        }, 10, 15, java.util.concurrent.TimeUnit.SECONDS);
    }

    public String start(String username, String password) throws Exception {
        return start(username, password, "unknown");
    }

    public String start(String username, String password, String clientIp) throws Exception {
        return spawn("password", Map.of("cmd", "login", "username", username, "password", password), clientIp);
    }

    /** 手机验证码登录：先拉起独立 Python 会话进程（保持 JSESSIONID），再等前端发码/填码。 */
    public String startSms(String phone) throws Exception {
        return startSms(phone, "unknown");
    }

    public String startSms(String phone, String clientIp) throws Exception {
        return spawn("sms", Map.of("cmd", "login_sms_start", "phone", phone), clientIp);
    }

    /** 扫码登录：拉起独立 Python 会话进程，二维码图片与扫码状态通过登录 WS 推送。 */
    public String startQr() throws Exception {
        return startQr("unknown");
    }

    public String startQr(String clientIp) throws Exception {
        return spawn("qr", Map.of("cmd", "qr_login"), clientIp);
    }

    private String spawn(String method, Map<String, Object> command, String clientIp) throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String loginWsTicket = TokenHashService.newToken();
        wsTickets.put(id, loginWsTicket);
        wsTicketAt.put(id, System.currentTimeMillis());
        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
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
        java.util.ArrayDeque<Long> hist;
        synchronized (admissionLock) {
            long now = System.currentTimeMillis();
            int total = 0;
            int sameIp = 0;
            int sameMethod = 0;
            for (Session old : sessions.values()) {
                if (old.finishedAt == 0 && old.proc.isAlive()) {
                    total++;
                    if (ip.equals(old.clientIp)) sameIp++;
                    if (method.equals(old.method)) sameMethod++;
                }
            }
            if (total >= maxTotalSessions) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "登录服务繁忙，请稍后重试");
            }
            if (sameIp >= maxPerIpSessions) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "当前网络登录会话过多，请稍后重试");
            }
            // 匿名 QR / 短信会话各自独立小配额，防止占满全局池把账号密码登录也一起拖垮
            if ("qr".equals(method) && sameMethod >= Math.max(1, maxQrSessions)) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "当前扫码登录人数较多，请稍后重试");
            }
            if ("sms".equals(method) && sameMethod >= Math.max(1, maxSmsSessions)) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "当前验证码登录人数较多，请稍后重试");
            }
            hist = startsByIp.computeIfAbsent(ip, k -> new java.util.ArrayDeque<>());
            synchronized (hist) {
                while (!hist.isEmpty() && now - hist.peekFirst() > 60_000L) hist.pollFirst();
                if (hist.size() >= maxStartsPerMinute) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "登录请求过于频繁，请稍后再试");
                }
                hist.addLast(now);
            }
            // 清理已经结束且超过 1 分钟的 IP 历史桶，避免长期运行时 Map 无限增长
            if (startsByIp.size() > 256) {
                startsByIp.entrySet().removeIf(e -> {
                    var q = e.getValue();
                    synchronized (q) {
                        while (!q.isEmpty() && now - q.peekFirst() > 60_000L) q.pollFirst();
                        return q.isEmpty();
                    }
                });
            }
            Process p = null;
            try {
                p = pb.start();
                Session s = new Session();
                s.proc = p;
                s.method = method;
                s.clientIp = ip;
                s.stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
                s.stdin.write(json.writeValueAsString(command));
                s.stdin.write("\n");
                s.stdin.flush();
                sessions.put(id, s);
                Thread t = new Thread(() -> pump(id, s), "login-" + id);
                t.setDaemon(true);
                t.start();
                return id;
            } catch (Exception e) {
                // 子进程启动/写命令失败：立即销毁，别留下僵尸进程
                if (p != null) {
                    try { p.destroyForcibly(); } catch (Exception ignored) {}
                }
                synchronized (hist) {
                    hist.pollLast();
                }
                throw e;
            }
        }
    }

    /** 短信发送服务端限频：同一登录会话 5 秒内不重复发，10 分钟最多 8 次。 */
    private long ttlMs(String method) {
        if ("qr".equals(method)) return Math.max(15, qrTtlSeconds) * 1000L;
        if ("sms".equals(method)) return Math.max(30, smsTtlSeconds) * 1000L;
        return Math.max(30, passwordTtlSeconds) * 1000L;
    }

    /** 短信发送服务端限频：同一登录会话 5 秒内不重复发，10 分钟最多 8 次。 */
    public void checkSmsRate(String id) {
        Session s = sessions.get(id);
        if (s == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "登录会话不存在，请重新获取验证码");
        }
        long now = System.currentTimeMillis();
        synchronized (s.smsSends) {
            while (!s.smsSends.isEmpty() && now - s.smsSends.peekFirst() > 600_000L) s.smsSends.pollFirst();
            if (!s.smsSends.isEmpty() && now - s.smsSends.peekLast() < 5_000L) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证码发送过于频繁，请稍后再试");
            }
            if (s.smsSends.size() >= 8) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证码发送次数过多，请重新获取登录会话");
            }
            s.smsSends.addLast(now);
        }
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
                if (node.has("detail")) {
                    log.warn("登录会话 {} 的失败详情（仅服务端日志，不返回客户端）: {}", id,
                            node.path("detail").asText("").substring(0, Math.min(400, node.path("detail").asText("").length())));
                }
                JsonNode outbound = publicEvent(node);
                if ("login".equals(type)) {
                    s.result = node;
                    socket.broadcast(id, outbound.toString());
                    return;
                }
                // captcha / sms_ready / sms / sms_verify / qr / qr_status 等交互事件全部转给前端
                if (!"hello".equals(type) && !"log".equals(type)) {
                    socket.broadcast(id, outbound.toString());
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (s.result == null) {
                ObjectNode err = json.createObjectNode();
                err.put("ok", false).put("error", "登录进程异常退出，请稍后重试");
                if (s.lastRaw != null && !s.lastRaw.isBlank()) {
                    log.warn("登录会话 {} 进程异常退出原始输出（仅服务端）: {}", id,
                            s.lastRaw.substring(0, Math.min(400, s.lastRaw.length())));
                }
                s.result = err;
                socket.broadcast(id, err.toString());
            }
            s.finishedAt = System.currentTimeMillis();
            try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
        }
    }

    public boolean sendCaptcha(String id, String value) {
        return sendCommand(id, Map.of("cmd", "captcha", "value", value));
    }

    public boolean sendSms(String id, String validate) {
        return sendCommand(id, Map.of("cmd", "sms_send", "validate", validate == null ? "" : validate));
    }

    public boolean verifySms(String id, String code) {
        return sendCommand(id, Map.of("cmd", "sms_verify", "code", code == null ? "" : code));
    }

    private boolean sendCommand(String id, Map<String, ?> command) {
        Session s = sessions.get(id);
        if (s == null) return false;
        try {
            s.stdin.write(json.writeValueAsString(command));
            s.stdin.write("\n");
            s.stdin.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 当前登录会话的方式；会话不存在返回 null。管理员入口只允许 password。 */
    public String methodOf(String id) {
        Session s = sessions.get(id);
        if (s != null) return s.method;
        return finalMethods.get(id);
    }

    /** 登录成功后的结果缓存：会话被 close 后，前端再查一次也能拿到（避免"会话不存在"） */
    private final Map<String, JsonNode> finalResults = new ConcurrentHashMap<>();
    private final Map<String, Long> finalAt = new ConcurrentHashMap<>();
    private final Map<String, String> finalMethods = new ConcurrentHashMap<>();

    /** 记录最终结果（含 token），供后续 status 重放，10 分钟后过期 */
    public void remember(String id, JsonNode result) {
        remember(id, result, null);
    }

    /** 记录最终结果并保留登录方式，供后续 status 重放；关闭会话时不再清掉这份缓存。 */
    public void remember(String id, JsonNode result, String method) {
        finalResults.put(id, result);
        finalAt.put(id, System.currentTimeMillis());
        if (method != null && !method.isBlank()) finalMethods.put(id, method);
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
        // 只关闭活会话/销毁进程；finalResults 重放缓存由 status 主动读取，10 分钟后自动清理。
        Session s = sessions.remove(id);
        socket.forget(id);
        if (s != null) {
            try { s.proc.destroyForcibly(); } catch (Exception ignored) {}
        }
    }

    /** 用户主动取消登录会话：连同重放缓存一起丢弃（成功登录读取结果后的清理也走这里）。 */
    public void cancel(String id) {
        finalResults.remove(id);
        finalAt.remove(id);
        finalMethods.remove(id);
        wsTickets.remove(id);
        wsTicketAt.remove(id);
        socket.forget(id);
        close(id);
    }

    /** 下发给登录页的短期 WS 票据（仅内存保存、随会话/10 分钟 TTL 失效）。 */
    public String wsTicket(String id) {
        return wsTickets.get(id);
    }

    /** 登录 WS 握手校验：必须同时匹配 loginId 与高熵票据；常量时间比较。 */
    public boolean validateLoginWs(String id, String ticket) {
        if (id == null || id.isBlank() || ticket == null || ticket.isBlank()) return false;
        String expected = wsTickets.get(id);
        Long at = wsTicketAt.get(id);
        if (expected == null || at == null || System.currentTimeMillis() - at > 600_000L
                || (!sessions.containsKey(id) && !finalResults.containsKey(id))) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), ticket.getBytes(StandardCharsets.UTF_8));
    }

    /** L-05：短信验证码校验服务端限次 + 最小间隔；超过 5 次直接销毁会话。 */
    public void checkSmsVerifyAllowed(String id) {
        Session s = sessions.get(id);
        if (s == null || !"sms".equals(s.method)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "登录会话不存在或已过期，请重新获取验证码");
        }
        long now = System.currentTimeMillis();
        synchronized (s) {
            if (s.smsVerifyAttempts >= 5) {
                closeAndClear(id);
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证码尝试次数过多，请重新获取验证码");
            }
            if (now < s.smsNextVerifyAt) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证码校验过于频繁，请稍后再试");
            }
            s.smsVerifyAttempts++;
            s.smsNextVerifyAt = now + 500;
        }
    }

    private void closeAndClear(String id) {
        finalResults.remove(id);
        finalAt.remove(id);
        finalMethods.remove(id);
        wsTickets.remove(id);
        wsTicketAt.remove(id);
        socket.forget(id);
        close(id);
    }

    /** 只向外发送安全字段：去掉 traceback/detail/cookies 等敏感或内部信息。 */
    private JsonNode publicEvent(JsonNode node) {
        if (!(node instanceof ObjectNode obj)) return node;
        ObjectNode copy = obj.deepCopy();
        copy.remove(java.util.List.of("detail", "traceback", "stack", "cookies"));
        return copy;
    }
}
