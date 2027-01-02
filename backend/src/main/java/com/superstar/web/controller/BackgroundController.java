package com.superstar.web.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 背景图：source 只有 yppp（api.yppp.net 随机二次元图）。
 *
 * api.yppp.net/pc.php 是 302 跳转到 cdn.yppp.net 的 webp：
 *   /api/bg      → 不跟随跳转，只把 Location 交出去（浏览器自己下载，快）
 *   /api/bg/raw  → 跟随跳转、由后端代取字节（浏览器被拦时兜底）
 *
 * source 传 none 表示关闭；传其它历史值（neko/setu/waifu）一律当 yppp 处理，免得老配置炸掉。
 */
@RestController
public class BackgroundController {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0 Safari/537.36";
    private static final String API = "https://api.yppp.net/pc.php";
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;

    private final ObjectMapper json = new ObjectMapper();
    private final com.superstar.web.service.PublicRateLimiter rateLimiter;
    private final com.superstar.web.service.ClientIpResolver clientIpResolver;
    /** 取 Location 用：不跟随跳转 */
    private final HttpClient noRedirect = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    /** 取图片字节用：跟随跳转 */
    private final HttpClient follow = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public BackgroundController(com.superstar.web.service.PublicRateLimiter rateLimiter,
                                com.superstar.web.service.ClientIpResolver clientIpResolver) {
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    private boolean allow(HttpServletRequest req, String action, int perIp, int global) {
        String ip = clientIpResolver.resolve(req);
        boolean ok = rateLimiter.allow("rl:bg:" + action + ":ip:" + ip, perIp, 60_000L)
                && rateLimiter.allow("rl:bg:" + action + ":global", global, 60_000L);
        if (!ok) {
            org.slf4j.LoggerFactory.getLogger(BackgroundController.class)
                    .warn("[security] background rate limited action={} ip={}", action, ip);
        }
        return ok;
    }

    @GetMapping("/api/bg")
    public ResponseEntity<Map<String, Object>> bg(@RequestParam(defaultValue = "yppp") String source,
                                                  HttpServletRequest request) {
        if ("none".equals(source)) {
            return ResponseEntity.ok().body(Map.of("ok", false, "error", "背景已关闭"));
        }
        if (!allow(request, "location", 30, 300)) {
            return ResponseEntity.status(429).body(Map.of("ok", false, "error", "背景请求过于频繁，请稍后再试"));
        }
        try {
            String url = pick();
            if (url == null) {
                return ResponseEntity.status(502).body(Map.of("ok", false, "error", "图片接口没给跳转地址"));
            }
            return ResponseEntity.ok()
                    .header("Cache-Control", "no-store")
                    .body(Map.of("ok", true, "url", url, "source", "yppp"));
        } catch (Exception e) {
            return ResponseEntity.status(502)
                    .body(Map.of("ok", false, "error", "取图失败: " + String.valueOf(e.getMessage()).substring(0, Math.min(60, String.valueOf(e.getMessage()).length()))));
        }
    }

    /** 兜底：浏览器直连被拦时走这里，由后端代取图片字节。 */
    @GetMapping("/api/bg/raw")
    public ResponseEntity<byte[]> raw(@RequestParam(defaultValue = "yppp") String source,
                                      HttpServletRequest request) {
        if ("none".equals(source)) return ResponseEntity.status(404).build();
        if (!allow(request, "raw", 10, 120)) return ResponseEntity.status(429).build();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(API))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", UA)
                    .header("Accept", "image/*")
                    .GET()
                    .build();
            HttpResponse<InputStream> r = follow.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() != 200) return ResponseEntity.status(502).build();
            long declared = r.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (declared > MAX_IMAGE_BYTES) {
                try (InputStream ignored = r.body()) { /* close */ }
                org.slf4j.LoggerFactory.getLogger(BackgroundController.class)
                        .warn("[security] background oversized response content-length={}", declared);
                return ResponseEntity.status(413).build();
            }
            try (InputStream in = r.body()) {
                if (in == null) return ResponseEntity.status(502).build();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_IMAGE_BYTES) {
                        org.slf4j.LoggerFactory.getLogger(BackgroundController.class)
                                .warn("[security] background response exceeded {} bytes, aborted", MAX_IMAGE_BYTES);
                        return ResponseEntity.status(413).build();
                    }
                    out.write(buf, 0, n);
                }
                byte[] body = out.toByteArray();
                if (body.length < 512) return ResponseEntity.status(502).build();
                String type = guessType(body);
                if (type == null) return ResponseEntity.status(502).build();
                return ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(type))
                        .header("Cache-Control", "no-store")
                        .body(body);
            }
        } catch (Exception e) {
            return ResponseEntity.status(502).build();
        }
    }

    /** 只发一次请求拿 302 的 Location，不下载图片本身。 */
    private String pick() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(API))
                .timeout(Duration.ofSeconds(6))
                .header("User-Agent", UA)
                .GET()
                .build();
        HttpResponse<Void> r = noRedirect.send(req, HttpResponse.BodyHandlers.discarding());
        String loc = r.headers().firstValue("location").orElse("");
        if (loc.startsWith("http")) return loc;
        // 少数情况下直接 200 回图：把 API 地址本身交出去，前端会走 /api/bg/raw
        if (r.statusCode() == 200) return API;
        return null;
    }

    private String guessType(byte[] b) {
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return "image/jpeg";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P') return "image/png";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[8] == 'W') return "image/webp";
        if (b.length > 2 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        return null;
    }
}
