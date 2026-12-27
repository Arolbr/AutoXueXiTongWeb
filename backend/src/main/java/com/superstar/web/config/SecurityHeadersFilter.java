package com.superstar.web.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 基础安全响应头；前端仍使用 localStorage Token，故用 CSP/禁止 MIME 嗅探/防嵌入降低 XSS 影响面。 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "SAMEORIGIN");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        // 短信点选验证改为项目自有弹层：图片由 <img> 直接显示（img-src 已允许 https），
        // 不再需要放行任何外部脚本/样式；这里仅额外允许页面原本使用的 Google Fonts。
        resp.setHeader("Content-Security-Policy",
                "default-src 'self' blob:; "
                + "script-src 'self'; "
                + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
                + "img-src 'self' data: blob: http: https:; font-src 'self' data: https://fonts.gstatic.com; "
                + "connect-src 'self' http: https: ws: wss:; "
                + "frame-src 'self' blob:; "
                + "object-src 'none'; frame-ancestors 'self'; base-uri 'self'");
        chain.doFilter(req, resp);
    }
}
