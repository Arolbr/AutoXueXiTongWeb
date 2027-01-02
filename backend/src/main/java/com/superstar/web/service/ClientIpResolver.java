package com.superstar.web.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 解析真实客户端 IP。
 *
 * 仅当直连来源（remoteAddr）属于受信任代理（默认本机回环，即 ngrok/本机反向代理）时，
 * 才读取 X-Forwarded-For / X-Real-IP；直连公网请求伪造这些头不会影响限流键。
 */
@Component
public class ClientIpResolver {
    private final Set<String> trustedProxies;

    public ClientIpResolver(@Value("${superstar.trusted-proxies:127.0.0.1,::1,0:0:0:0:0:0:0:1}") String trusted) {
        this.trustedProxies = Arrays.stream((trusted == null ? "" : trusted).split(","))
                .map(ClientIpResolver::normalize)
                .filter(s -> !s.isBlank())
                .collect(Collectors.toSet());
    }

    public String resolve(HttpServletRequest req) {
        String remote = normalize(req.getRemoteAddr());
        if (!trustedProxies.contains(remote)) return remote.isBlank() ? "unknown" : remote;
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] parts = xff.split(",");
            // 从右向左取第一个非受信任代理地址：最右侧才是离我们最近的代理追加的真实来源，
            // 客户端自己伪造在最左侧的 X-Forwarded-For 不会成为限流键。
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = normalize(parts[i]);
                if (isValidIp(candidate) && !trustedProxies.contains(candidate)) return candidate;
            }
        }
        String realIp = normalize(req.getHeader("X-Real-IP"));
        if (isValidIp(realIp)) return realIp;
        return remote.isBlank() ? "unknown" : remote;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        String s = value.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        // 去掉 IPv4-mapped IPv6 前缀，避免同一地址算出两个限流键
        if (s.startsWith("::ffff:")) s = s.substring(7);
        return s;
    }

    private static boolean isValidIp(String s) {
        if (s == null || s.isBlank() || s.length() > 45) return false;
        if (s.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            for (String p : s.split("\\.")) {
                int n;
                try {
                    n = Integer.parseInt(p);
                } catch (NumberFormatException e) {
                    return false;
                }
                if (n < 0 || n > 255) return false;
            }
            return true;
        }
        return s.contains(":") && s.matches("[0-9a-f:]+");
    }
}
