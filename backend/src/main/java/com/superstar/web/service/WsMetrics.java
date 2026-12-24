package com.superstar.web.service;

import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 线程安全的 WebSocket 在线指标（只存内存计数，不写数据库）：
 * - 各通道当前连接数：user / admin / task / login；
 * - 在线用户数：当前持有 user 或 task 通道的非管理员用户去重数（同一用户多标签页/多任务只算 1 人）；
 * - 所有计数通过 session 生命周期 opened/closed 更新，closed 幂等。
 */
@Service
public class WsMetrics {
    private final Map<String, Set<String>> sessionsByKind = new ConcurrentHashMap<>();
    private final Map<String, Long> sessionOnlineUser = new ConcurrentHashMap<>();
    private final Map<String, String> sessionKind = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> userSessionCounts = new ConcurrentHashMap<>();

    public WsMetrics() {
        for (String k : new String[]{"user", "admin", "task", "login"}) sessionsByKind.put(k, ConcurrentHashMap.newKeySet());
    }

    public synchronized void opened(String kind, WebSocketSession session, Long onlineUserId) {
        if (session == null) return;
        String sid = session.getId();
        if (sessionKind.containsKey(sid)) return;   // 幂等：同一个 session 不重复计数
        sessionKind.put(sid, kind);
        sessionsByKind.computeIfAbsent(kind, k -> ConcurrentHashMap.newKeySet()).add(sid);
        if (onlineUserId != null) {
            sessionOnlineUser.put(sid, onlineUserId);
            userSessionCounts.computeIfAbsent(onlineUserId, k -> new AtomicInteger()).incrementAndGet();
        }
    }

    public synchronized void closed(String kind, WebSocketSession session) {
        if (session == null) return;
        String sid = session.getId();
        if (!sessionKind.containsKey(sid)) return;
        sessionKind.remove(sid);
        sessionsByKind.computeIfAbsent(kind, k -> ConcurrentHashMap.newKeySet()).remove(sid);
        Long uid = sessionOnlineUser.remove(sid);
        if (uid != null) {
            AtomicInteger n = userSessionCounts.get(uid);
            if (n != null) {
                if (n.decrementAndGet() <= 0) userSessionCounts.remove(uid);
            }
        }
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        int user = size("user"), admin = size("admin"), task = size("task"), login = size("login");
        m.put("total", user + admin + task + login);
        m.put("user", user);
        m.put("admin", admin);
        m.put("task", task);
        m.put("login", login);
        m.put("onlineUsers", userSessionCounts.size());
        return m;
    }

    private int size(String kind) {
        Set<String> s = sessionsByKind.get(kind);
        return s == null ? 0 : s.size();
    }
}
