package com.superstar.web.service;

import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket 一次性票据：前端先用 HTTP（带 X-Token）换 ticket，
 * 再用 ?ticket= 握手。票据 30 秒过期、用一次即废，
 * 避免把长期 token 暴露在 URL / 访问日志里。
 */
@Service
public class WsTicketService {

    public record Ticket(Long userId, Long taskId, String scope, long expireAt) {}

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    public String issue(Long userId, Long taskId, String scope) {
        cleanup();
        String id = UUID.randomUUID().toString().replace("-", "");
        tickets.put(id, new Ticket(userId, taskId, scope, System.currentTimeMillis() + 30_000));
        return id;
    }

    /** 取出并作废；过期或不存在返回 null。 */
    public Ticket consume(String id) {
        if (id == null || id.isBlank()) return null;
        Ticket t = tickets.remove(id);
        if (t == null) return null;
        return t.expireAt() < System.currentTimeMillis() ? null : t;
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        tickets.entrySet().removeIf(e -> e.getValue().expireAt() < now);
    }
}
