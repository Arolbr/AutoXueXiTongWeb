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
        resp.setHeader("Content-Security-Policy",
                "default-src 'self' blob:; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                + "img-src 'self' data: blob: http: https:; font-src 'self' data:; "
                + "connect-src 'self' http: https: ws: wss:; frame-ancestors 'self'; base-uri 'self'");
        chain.doFilter(req, resp);
    }
}
