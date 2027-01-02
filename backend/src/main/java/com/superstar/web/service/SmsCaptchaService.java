package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 学习通短信登录前的官方点选验证码（textclick）服务端代理。
 *
 * 流程：get/conf -> get/verification/image -> 前端展示原图并让用户点选 -> check/verification/result -> 得到 validate。
 * 前端不再动态加载第三方 load.min.js / jQuery，避免嵌入页面的脚本加载、主题与回调兼容问题。
 */
@Service
public class SmsCaptchaService {
    private static final Logger log = LoggerFactory.getLogger(SmsCaptchaService.class);
    private static final String CAPTCHA_ID = "GcXX5vewqE7DezKGlyvleKCnkTglvGpL";
    private static final String BASE = "https://captcha.chaoxing.com/captcha/";
    private static final String TYPE = "textclick";
    private static final String VERSION = "1.1.20";
    private static final String UA = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final long CHALLENGE_TTL_MS = 6 * 60_000L;
    private static final long IMAGE_TOKEN_TTL_MS = 300_000L;
    private static final int MAX_CHALLENGES = 400;
    private static final int MAX_CONCURRENT_EXTERNAL = 4;
    private static final Pattern TARGET_PATTERN = Pattern.compile("\"([^\"]+)\"");

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    /** 限制同时向学习通验证码服务发起的请求数，避免登录入口被匿名请求拖垮。 */
    private final Semaphore externalSlots = new Semaphore(MAX_CONCURRENT_EXTERNAL, true);
    /** 正在处理 + 已存储的挑战总数（原子计数，避免并发请求绕过上限）。 */
    private final AtomicInteger activeChallenges = new AtomicInteger();

    private static final class Challenge {
        final String tokenId;
        final String iv;
        final long expiresAt;

        Challenge(String tokenId, String iv, long expiresAt) {
            this.tokenId = tokenId;
            this.iv = iv;
            this.expiresAt = expiresAt;
        }
    }

    /** 新建一次点选挑战，返回官方验证图片、提示文字（3 个目标字）和一次性 challengeId。 */
    public Map<String, Object> create(String rawReferer) throws Exception {
        cleanup();
        if (activeChallenges.incrementAndGet() > MAX_CHALLENGES) {
            activeChallenges.decrementAndGet();
            throw new IllegalStateException("验证请求过多，请稍后再试");
        }
        boolean stored = false;
        boolean slot = false;
        try {
            if (!externalSlots.tryAcquire(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("验证服务繁忙，请稍后再试");
            }
            slot = true;
            String referer = safeReferer(rawReferer);
            long now = System.currentTimeMillis();

            Map<String, String> confParams = new LinkedHashMap<>();
            confParams.put("callback", "cx_captcha_function");
            confParams.put("captchaId", CAPTCHA_ID);
            confParams.put("_", String.valueOf(now));
            JsonNode conf = parseJsonp(get(BASE + "get/conf", confParams));
            long serverTime = conf.path("t").asLong(now);
            String t = String.valueOf(serverTime);

            String captchaKey = md5(t + UUID.randomUUID());
            String imageToken = md5(t + CAPTCHA_ID + TYPE + captchaKey) + ":" + (serverTime + IMAGE_TOKEN_TTL_MS);
            String iv = md5(CAPTCHA_ID + TYPE + System.currentTimeMillis() + UUID.randomUUID());

            Map<String, String> imageParams = new LinkedHashMap<>();
            imageParams.put("callback", "cx_captcha_function");
            imageParams.put("captchaId", CAPTCHA_ID);
            imageParams.put("type", TYPE);
            imageParams.put("version", VERSION);
            imageParams.put("captchaKey", captchaKey);
            imageParams.put("token", imageToken);
            imageParams.put("referer", referer);
            imageParams.put("iv", iv);
            imageParams.put("_", String.valueOf(System.currentTimeMillis()));
            JsonNode imageRes = parseJsonp(get(BASE + "get/verification/image", imageParams));

            String tokenId = imageRes.path("token").asText("");
            JsonNode vo = imageRes.path("imageVerificationVo");
            String imageUrl = vo.path("originImage").asText("");
            String context = vo.path("context").asText("");
            if (tokenId.isBlank() || !isAllowedImageUrl(imageUrl)) {
                throw new IllegalStateException("学习通安全验证服务返回异常，请重试");
            }
            List<String> targets = new ArrayList<>();
            Matcher m = TARGET_PATTERN.matcher(context);
            while (m.find() && targets.size() < 3) {
                String s = m.group(1).trim();
                if (!s.isEmpty()) targets.add(s);
            }
            if (targets.size() < 3) {
                throw new IllegalStateException("学习通安全验证提示异常，请重试");
            }

            String id = UUID.randomUUID().toString().replace("-", "");
            challenges.put(id, new Challenge(tokenId, iv, System.currentTimeMillis() + CHALLENGE_TTL_MS));
            stored = true;

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("challengeId", id);
            out.put("imageUrl", imageUrl);
            out.put("targets", targets);
            out.put("expiresIn", 300);
            return out;
        } finally {
            if (slot) externalSlots.release();
            if (!stored) activeChallenges.decrementAndGet();
        }
    }

    /** 提交用户点选的 3 个坐标（按提示顺序，基于 320x160 原图），成功返回官方 validate。 */
    public Map<String, Object> verify(String challengeId, List<int[]> clicks) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (challengeId == null || challengeId.isBlank()) {
            out.put("ok", false);
            out.put("error", "验证参数无效，请刷新重试");
            out.put("refresh", true);
            return out;
        }
        Challenge ch = challenges.remove(challengeId);
        if (ch != null) activeChallenges.decrementAndGet();
        if (ch == null || ch.expiresAt < System.currentTimeMillis()) {
            out.put("ok", false);
            out.put("error", "验证已过期，请重新点选");
            out.put("refresh", true);
            return out;
        }
        if (clicks == null || clicks.size() != 3) {
            out.put("ok", false);
            out.put("error", "请依次点击提示的 3 个字");
            out.put("refresh", false);
            return out;
        }
        ArrayNode arr = json.createArrayNode();
        for (int[] c : clicks) {
            if (c == null || c.length != 2 || c[0] < 0 || c[0] > 320 || c[1] < 0 || c[1] > 160) {
                out.put("ok", false);
                out.put("error", "验证坐标无效，请重新点选");
                out.put("refresh", true);
                return out;
            }
            ObjectNode point = json.createObjectNode();
            point.put("x", c[0]);
            point.put("y", c[1]);
            arr.add(point);
        }
        boolean slot = false;
        try {
            if (!externalSlots.tryAcquire(2, TimeUnit.SECONDS)) {
                out.put("ok", false);
                out.put("error", "学习通安全验证服务繁忙，请稍后重试");
                out.put("refresh", true);
                return out;
            }
            slot = true;
            Map<String, String> params = new LinkedHashMap<>();
            params.put("callback", "cx_captcha_function");
            params.put("captchaId", CAPTCHA_ID);
            params.put("type", TYPE);
            params.put("token", ch.tokenId);
            params.put("textClickArr", json.writeValueAsString(arr));
            params.put("coordinate", "[]");
            params.put("runEnv", "10");
            params.put("version", VERSION);
            params.put("t", "c");
            params.put("iv", ch.iv);
            params.put("_", String.valueOf(System.currentTimeMillis()));
            JsonNode res = parseJsonp(get(BASE + "check/verification/result", params));
            if (res.path("error").asInt(-1) == 0 && res.path("result").asBoolean(false)) {
                String extra = res.path("extraData").asText("");
                String validate = "";
                if (!extra.isBlank()) {
                    JsonNode extraNode = json.readTree(extra);
                    validate = extraNode.path("validate").asText("");
                }
                if (!validate.startsWith("validate_" + CAPTCHA_ID + "_")) {
                    out.put("ok", false);
                    out.put("error", "学习通验证结果异常，请重试");
                    out.put("refresh", true);
                    return out;
                }
                out.put("ok", true);
                out.put("validate", validate);
                return out;
            }
            log.info("sms captcha rejected: error={} msg={}", res.path("error").asInt(-1), res.path("msg").asText(""));
            out.put("ok", false);
            out.put("error", "验证未通过，请重新点选");
            out.put("refresh", true);
            return out;
        } catch (Exception e) {
            log.warn("sms captcha verify failed: {}", e.toString());
            out.put("ok", false);
            out.put("error", "学习通安全验证服务暂时不可用，请稍后重试");
            out.put("refresh", true);
            return out;
        } finally {
            if (slot) externalSlots.release();
        }
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        challenges.entrySet().removeIf(e -> {
            boolean expired = e.getValue().expiresAt < now;
            if (expired) activeChallenges.decrementAndGet();
            return expired;
        });
    }

    private String safeReferer(String raw) {
        String fallback = "https://passport2.chaoxing.com/login?loginType=2&newversion=true&fid=-1";
        if (raw == null || raw.isBlank()) return fallback;
        try {
            URI u = URI.create(raw.trim());
            String scheme = u.getScheme();
            if (("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && u.getHost() != null && !u.getHost().isBlank()) {
                return u.toString();
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private boolean isAllowedImageUrl(String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            return "https".equalsIgnoreCase(u.getScheme()) && host != null
                    && (host.equals("captcha-b.chaoxing.com") || host.endsWith(".chaoxing.com"));
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode parseJsonp(String body) throws Exception {
        if (body == null) throw new IllegalStateException("empty captcha response");
        int a = body.indexOf('(');
        int b = body.lastIndexOf(')');
        if (a < 0 || b <= a) throw new IllegalStateException("invalid captcha response");
        return json.readTree(body.substring(a + 1, b));
    }

    private String get(String base, Map<String, String> params) throws Exception {
        StringBuilder q = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (q.length() > 0) q.append('&');
            q.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8));
            q.append('=');
            q.append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "?" + q))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", UA)
                .header("Accept", "*/*")
                .header("Referer", "https://captcha.chaoxing.com/")
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) throw new IllegalStateException("captcha HTTP " + resp.statusCode());
        return resp.body();
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
    }
}
