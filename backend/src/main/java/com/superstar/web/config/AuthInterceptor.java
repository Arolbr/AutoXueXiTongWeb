package com.superstar.web.config;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ATTR = "appUser";
    private final AppUserMapper userMapper;

    public AuthInterceptor(AppUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        String path = req.getRequestURI();
        // 登录接口、登录页的背景图（/api/bg 和 /api/bg/raw）都要免鉴权
        if (path.startsWith("/api/auth/") || path.startsWith("/api/bg")) return true;
        String token = req.getHeader("X-Token");
        AppUser u = (token == null || token.isBlank()) ? null
                : userMapper.selectOne(new QueryWrapper<AppUser>()
                        .eq("token", token).or().eq("admin_token", token).last("limit 1"));
        if (u == null) {
            resp.setStatus(401);
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().write("{\"ok\":false,\"error\":\"未登录或会话过期\"}");
            return false;
        }
        req.setAttribute(USER_ATTR, u);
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
