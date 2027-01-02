package com.superstar.web.config;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.TokenHashService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

@Component
public class AuthInterceptor implements HandlerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(AuthInterceptor.class);

    public static final String USER_ATTR = "appUser";
    public static final String AUTH_TYPE = "authType";   // user / admin
    private final AppUserMapper userMapper;
    private final TokenHashService tokenHashService;

    public AuthInterceptor(AppUserMapper userMapper, TokenHashService tokenHashService) {
        this.userMapper = userMapper;
        this.tokenHashService = tokenHashService;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        // 使用规范化后的路径做鉴权（M-01/L-04 修复）：
        // Spring MVC 映射前会解码百分号编码并去掉 matrix 参数；若这里只看原始 URI，
        // `/api/%61dmin/users`、`/api/admin;x/users` 会绕过 Token 类型隔离。
        // 对含分号/编码分隔符/点段/双斜杠等歧义路径一律 400 拒绝，再按解码后的路径判断。
        String raw = req.getRequestURI() == null ? "" : req.getRequestURI();
        String lowerRaw = raw.toLowerCase(Locale.ROOT);
        if (raw.indexOf(';') >= 0 || raw.indexOf('\\') >= 0
                || lowerRaw.contains("%3b") || lowerRaw.contains("%2f") || lowerRaw.contains("%5c") || lowerRaw.contains("%00")) {
            log.warn("[security] reject ambiguous request path remote={} path={}", req.getRemoteAddr(),
                    raw.substring(0, Math.min(120, raw.length())));
            writeJson(resp, 400, "请求路径不合法");
            return false;
        }
        String path;
        try {
            path = UriUtils.decode(raw, StandardCharsets.UTF_8);
        } catch (Exception e) {
            writeJson(resp, 400, "请求路径不合法");
            return false;
        }
        String context = req.getContextPath() == null ? "" : req.getContextPath();
        if (!context.isEmpty() && path.startsWith(context)) path = path.substring(context.length());
        if (path.contains(";") || path.contains("\\") || path.indexOf('\0') >= 0
                || path.contains("//") || path.contains("/./") || path.contains("/../")
                || path.endsWith("/.") || path.endsWith("/..")) {
            writeJson(resp, 400, "请求路径不合法");
            return false;
        }
        if (!path.startsWith("/")) path = "/" + path;
        boolean adminPath = isAdminPath(path);
        // 登录接口、登录页的背景图（/api/bg 和 /api/bg/raw）都要免鉴权
        if (path.startsWith("/api/auth/") || path.equals("/api/bg") || path.startsWith("/api/bg/")) return true;
        String token = req.getHeader("X-Token");
        AppUser u = null;
        String authType = null;
        boolean expired = false;
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        if (token != null && !token.isBlank()) {
            String digest = TokenHashService.hash(token.trim());
            u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("token", digest).last("limit 1"));
            if (u != null) {
                if (u.getTokenExpiresAt() == null || !u.getTokenExpiresAt().isAfter(now)) {
                    expired = true;
                    u = null;
                } else {
                    authType = "user";
                }
            } else {
                u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("admin_token", digest).last("limit 1"));
                if (u != null) {
                    if (u.getAdminTokenExpiresAt() == null || !u.getAdminTokenExpiresAt().isAfter(now)) {
                        expired = true;
                        u = null;
                    } else {
                        authType = "admin";
                    }
                }
            }
        }
        if (u == null) {
            writeJson(resp, 401, expired ? "登录已过期，请重新登录" : "未登录或会话过期");
            return false;
        }
        req.setAttribute(USER_ATTR, u);
        req.setAttribute(AUTH_TYPE, authType);
        // 管理员 Token 只允许访问管理端接口与换 WebSocket ticket；普通用户 Token 不能访问管理端接口
        if ("admin".equals(authType)) {
            boolean allowed = adminPath || path.equals("/api/ws/ticket") || path.equals("/api/version");
            if (!allowed) {
                log.warn("[security] admin token used on non-admin path remote={} path={}", req.getRemoteAddr(),
                        path.substring(0, Math.min(120, path.length())));
                writeJson(resp, 403, "管理员令牌仅用于管理员接口");
                return false;
            }
        } else if ("user".equals(authType) && adminPath) {
            log.warn("[security] user token attempted admin path remote={} path={} uid={}", req.getRemoteAddr(),
                    path.substring(0, Math.min(120, path.length())), u.getId());
            writeJson(resp, 403, "需要管理员权限");
            return false;
        }
        // 封禁账号：即使已经登录过（token 还在），也一律挡在业务接口外面
        if (u.getBanned() != null && u.getBanned() == 1) {
            log.warn("[security] banned account rejected remote={} path={}", req.getRemoteAddr(), path);
            writeJson(resp, 403, "账号已被管理员封禁");
            return false;
        }
        return true;
    }

    private static boolean isAdminPath(String path) {
        return path.equals("/api/admin") || path.startsWith("/api/admin/");
    }

    private void writeJson(HttpServletResponse resp, int status, String error) throws java.io.IOException {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write("{\"ok\":false,\"error\":\"" + error + "\"}");
    }
}
