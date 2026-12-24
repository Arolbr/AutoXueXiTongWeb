package com.superstar.web.config;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一安全错误响应：
 * - 业务主动抛出的 ResponseStatusException（400/402/403/404/409/429 等）保留安全的中文 reason，前端可直接提示；
 * - 5xx 与任何未预期异常只返回通用中文提示，绝不把 SQL、路径、类名、堆栈或密钥返回客户端；
 * - 完整异常栈只写服务端日志，便于排查。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleStatus(ResponseStatusException e, HttpServletRequest req) {
        int code = e.getStatusCode().value();
        String reason = e.getReason();
        if (code >= 500 || reason == null || reason.isBlank()) {
            HttpStatus hs = HttpStatus.resolve(code);
            reason = code >= 500 ? "服务暂时不可用，请稍后重试" : (hs != null ? hs.getReasonPhrase() : "请求失败");
        }
        if (code >= 500) log.error("请求失败 {} {}: {}", code, req.getRequestURI(), e.toString());
        return body(code, reason);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleAny(Exception e, HttpServletRequest req) {
        log.error("未处理的请求异常 {} {}", req.getMethod(), req.getRequestURI(), e);
        return body(500, "服务暂时不可用，请稍后重试");
    }

    /** 浏览器自动请求的 /favicon.ico 或其他缺失静态资源：按正常 404 返回，不打 ERROR 堆栈、不伪装成 500。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Void> handleNoResource(NoResourceFoundException e, HttpServletRequest req) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }

    private static ResponseEntity<Map<String, Object>> body(int status, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("status", status);
        m.put("error", message);
        m.put("message", message);
        return ResponseEntity.status(status).body(m);
    }
}
