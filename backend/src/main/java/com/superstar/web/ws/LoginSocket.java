package com.superstar.web.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.service.WsMetrics;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 登录过程实时事件通道；握手必须验证 loginId + 独立高熵票据（见 LoginHandshakeInterceptor）。 */
@Component
public class LoginSocket extends TextWebSocketHandler {

    private final Map<String, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();
    /** 每个登录房间最后一条安全事件：先出结果、后连 WS 时补发，最多缓存 10 分钟 */
    private final Map<String, String> lastByRoom = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAt = new ConcurrentHashMap<>();
    private static final long CACHE_TTL_MS = 600_000L;
    private final ObjectMapper json = new ObjectMapper();
    private final WsMetrics metrics;

    public LoginSocket(WsMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        cleanupCache();
        String room = id(session);
        rooms.computeIfAbsent(room, k -> ConcurrentHashMap.newKeySet()).add(session);
        metrics.opened("login", session, null);
        String last = lastByRoom.get(room);
        Long at = lastAt.get(room);
        if (last != null && at != null && System.currentTimeMillis() - at <= CACHE_TTL_MS) {
            try {
                session.sendMessage(new TextMessage(last));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        metrics.closed("login", session);
        String room = id(session);
        Set<WebSocketSession> set = rooms.get(room);
        if (set != null) {
            set.remove(session);
            if (set.isEmpty()) rooms.remove(room, set);
        }
    }

    public void broadcast(String loginId, String payload) {
        if (payload == null) return;
        // 登录事件不向浏览器广播/缓存 cookies、traceback、detail 等敏感或内部调试字段
        try {
            JsonNode parsed = json.readTree(payload);
            if (parsed instanceof ObjectNode obj) {
                obj.remove(List.of("cookies", "detail", "traceback", "stack"));
                payload = obj.toString();
            } else {
                return;
            }
        } catch (Exception ignored) {
            return; // 非 JSON 不转发
        }
        if (!payload.contains("\"type\":\"log\"")
                && (payload.contains("\"ok\"") || payload.contains("\"captcha\"")
                    || payload.contains("\"qr\"") || payload.contains("\"qr_status\"")
                    || payload.contains("\"sms\"") || payload.contains("\"sms_verify\""))) {
            lastByRoom.put(loginId, payload);
            lastAt.put(loginId, System.currentTimeMillis());
        }
        Set<WebSocketSession> set = rooms.get(loginId);
        if (set == null) return;
        for (WebSocketSession s : set) {
            try {
                if (s.isOpen()) s.sendMessage(new TextMessage(payload));
            } catch (Exception ignored) {
            }
        }
    }

    /** 登录结束/取消时清掉该房间的事件缓存。 */
    public void forget(String loginId) {
        lastByRoom.remove(loginId);
        lastAt.remove(loginId);
    }

    /** 清理过期缓存与空房间（由 LoginService 定时器每分钟调用，新连接时也惰性清理）。 */
    public void cleanupCache() {
        long now = System.currentTimeMillis();
        List<String> expired = new ArrayList<>();
        lastByRoom.keySet().forEach(k -> {
            Long at = lastAt.get(k);
            if (at == null || now - at > CACHE_TTL_MS) expired.add(k);
        });
        for (String k : expired) {
            lastByRoom.remove(k);
            lastAt.remove(k);
        }
        rooms.entrySet().removeIf(e -> e.getValue().isEmpty() && !lastByRoom.containsKey(e.getKey()));
    }

    private String id(WebSocketSession session) {
        String path = session.getUri() == null ? "" : session.getUri().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
