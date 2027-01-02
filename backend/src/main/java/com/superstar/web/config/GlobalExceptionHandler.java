package com.superstar.web.config;

import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一安全错误响应：
 * - 客户端协议错误（400/405/413/415）返回明确状态码，不记录 ERROR 堆栈；
 * - 业务主动抛出的 ResponseStatusException 保留安全中文 reason；
 * - 5xx 与未预期异常只返回通用中文提示，完整堆栈只写服务端日志。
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

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethod(HttpRequestMethodNotSupportedException e) {
        return body(405, "请求方法不支持");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaType(HttpMediaTypeNotSupportedException e) {
        return body(415, "不支持的请求内容类型");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, StreamConstraintsException.class})
    public ResponseEntity<Map<String, Object>> handleUnreadable(Exception e, HttpServletRequest req) {
        log.debug("请求体解析失败 {} {}: {}", req.getMethod(), req.getRequestURI(), e.getClass().getSimpleName());
        return body(400, "请求体格式错误或字段不合法");
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> handleBadParam(Exception e, HttpServletRequest req) {
        log.debug("请求参数错误 {} {}: {}", req.getMethod(), req.getRequestURI(), e.getClass().getSimpleName());
        return body(400, "请求参数格式错误");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleTooLarge(MaxUploadSizeExceededException e) {
        return body(413, "上传文件过大");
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
