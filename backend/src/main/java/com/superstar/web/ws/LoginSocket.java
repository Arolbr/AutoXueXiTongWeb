package com.superstar.web.ws;

import org.springframework.stereotype.Component;
import com.superstar.web.service.WsMetrics;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class LoginSocket extends TextWebSocketHandler {

    private final Map<String, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();
    /** 每个登录房间的最后一条消息：先出结果、后连 WS 时补发，避免前端永远转圈 */
    private final Map<String, String> lastByRoom = new ConcurrentHashMap<>();
    private final WsMetrics metrics;

    public LoginSocket(WsMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String room = id(session);
        rooms.computeIfAbsent(room, k -> ConcurrentHashMap.newKeySet()).add(session);
        metrics.opened("login", session, null);
        String last = lastByRoom.get(room);
        if (last != null) {
            try {
                session.sendMessage(new TextMessage(last));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, org.springframework.web.socket.CloseStatus status) {
        metrics.closed("login", session);
        Set<WebSocketSession> set = rooms.get(id(session));
        if (set != null) set.remove(session);
    }

    public void broadcast(String loginId, String payload) {
        // 先记下来：即使此刻还没人连，后来的连接也能拿到结果
        if (payload != null && !payload.contains("\"type\":\"log\"")
                && (payload.contains("\"ok\"") || payload.contains("\"captcha\"")
                    || payload.contains("\"qr\"") || payload.contains("\"qr_status\"")
                    || payload.contains("\"sms\"") || payload.contains("\"sms_verify\""))) {
            lastByRoom.put(loginId, payload);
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

    /** 登录结束（出结果）后清掉缓存，避免内存堆积 */
    public void forget(String loginId) {
        lastByRoom.remove(loginId);
    }

    private String id(WebSocketSession session) {
        String path = session.getUri() == null ? "" : session.getUri().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
