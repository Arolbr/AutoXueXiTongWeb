package com.superstar.web.config;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.TokenHashService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {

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
        String path = req.getRequestURI();
        // 登录接口、登录页的背景图（/api/bg 和 /api/bg/raw）都要免鉴权
        if (path.startsWith("/api/auth/") || path.startsWith("/api/bg") || path.equals("/api/version")) return true;
        String token = req.getHeader("X-Token");
        AppUser u = null;
        String authType = null;
        if (token != null && !token.isBlank()) {
            String digest = TokenHashService.hash(token.trim());
            u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("token", digest).last("limit 1"));
            if (u != null) {
                authType = "user";
            } else {
                u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("admin_token", digest).last("limit 1"));
                if (u != null) authType = "admin";
            }
        }
        if (u == null) {
            resp.setStatus(401);
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().write("{\"ok\":false,\"error\":\"未登录或会话过期\"}");
            return false;
        }
        req.setAttribute(USER_ATTR, u);
        req.setAttribute(AUTH_TYPE, authType);
        // 管理员 Token 只允许访问管理端接口与换 WebSocket ticket；普通用户 Token 不能访问管理端接口
        if ("admin".equals(authType)) {
            boolean allowed = path.startsWith("/api/admin/") || path.equals("/api/ws/ticket");
            if (!allowed) {
                resp.setStatus(403);
                resp.setContentType("application/json;charset=UTF-8");
                resp.getWriter().write("{\"ok\":false,\"error\":\"管理员令牌仅用于管理员接口\"}");
                return false;
            }
        } else if ("user".equals(authType) && path.startsWith("/api/admin/")) {
            resp.setStatus(403);
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().write("{\"ok\":false,\"error\":\"需要管理员权限\"}");
            return false;
        }
        // 封禁账号：即使已经登录过（token 还在），也一律挡在业务接口外面
        if (u.getBanned() != null && u.getBanned() == 1) {
            resp.setStatus(403);
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().write("{\"ok\":false,\"error\":\"账号已被管理员封禁\"}");
            return false;
        }
        return true;
    }
}
