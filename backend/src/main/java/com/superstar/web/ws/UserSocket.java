package com.superstar.web.ws;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.WsTicketService;
import com.superstar.web.service.WsMetrics;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用户级通道：目前只用来把「你被封禁了」这件事立刻推到浏览器。
 *
 * 为什么需要它：封禁是服务端动作，可用户可能正停在任务页发呆。
 * 光靠 API 403 只能在他下一次请求时才发现；有了这条通道，
 * 管理员一点封禁，浏览器当场退回登录页。
 *
 * 握手只接受一次性 ticket：/ws/user?ticket=xxx（由 /api/ws/ticket 换取，scope=user）。
 */
@Component
public class UserSocket extends TextWebSocketHandler {

    private static final CloseStatus UNAUTHORIZED = new CloseStatus(4401, "unauthorized");

    private final AppUserMapper userMapper;
    private final WsTicketService tickets;
    private final WsMetrics metrics;
    /** userId -> 该用户的全部标签页 */
    private final Map<Long, Set<WebSocketSession>> sessions = new ConcurrentHashMap<>();
    /** 会话 -> 用户（断开时按这个移除，不依赖已关闭会话的 URI） */
    private final Map<WebSocketSession, Long> owner = new ConcurrentHashMap<>();

    public UserSocket(AppUserMapper userMapper, WsTicketService tickets, WsMetrics metrics) {
        this.userMapper = userMapper;
        this.tickets = tickets;
        this.metrics = metrics;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        AppUser u = userOf(session);
        if (u == null) {
            try {
                session.close(UNAUTHORIZED);
            } catch (Exception ignored) {
            }
            return;
        }
        owner.put(session, u.getId());
        sessions.computeIfAbsent(u.getId(), k -> ConcurrentHashMap.newKeySet()).add(session);
        metrics.opened("user", session, u.getId());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        metrics.closed("user", session);
        Long userId = owner.remove(session);
        if (userId == null) return;
        Set<WebSocketSession> set = sessions.get(userId);
        if (set != null) {
            set.remove(session);
            if (set.isEmpty()) sessions.remove(userId);
        }
    }

    /** 通知该用户的每个标签页：你被封了。发完就断开。 */
    /** 给某个用户的所有标签页推一条变更通知（前端据此刷新，不用轮询）。 */
    public void signal(Long userId, String scope) {
        Set<WebSocketSession> set = sessions.get(userId);
        if (set == null || set.isEmpty()) return;
        String payload = "{\"type\":\"change\",\"scope\":\"" + scope + "\"}";
        for (WebSocketSession s : set) {
            try {
                if (s.isOpen()) s.sendMessage(new TextMessage(payload));
            } catch (Exception ignored) {
            }
        }
    }

    /** 广播给所有在线用户（如管理员上传/删除联系方式二维码后刷新状态）。 */
    public void broadcastAll(String scope) {
        String payload = "{\"type\":\"change\",\"scope\":\"" + scope + "\"}";
        java.util.Set<WebSocketSession> sent = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Set<WebSocketSession> set : sessions.values()) {
            for (WebSocketSession s : set) {
                if (!sent.add(s)) continue;
                try {
                    if (s.isOpen()) s.sendMessage(new TextMessage(payload));
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void banned(Long userId) {
        Set<WebSocketSession> set = sessions.remove(userId);
        if (set == null) return;
        String payload = "{\"type\":\"banned\"}";
        for (WebSocketSession s : set) {
            owner.remove(s);
            metrics.closed("user", s);
            try {
                if (s.isOpen()) s.sendMessage(new TextMessage(payload));
            } catch (Exception ignored) {
            }
            try {
                s.close(new CloseStatus(4403, "banned"));
            } catch (Exception ignored) {
            }
        }
    }

    private AppUser userOf(WebSocketSession session) {
        try {
            String query = session.getUri() == null ? "" : session.getUri().getQuery();
            String tk = null;
            if (query != null && !query.isBlank()) {
                for (String kv : query.split("&")) {
                    int i = kv.indexOf('=');
                    if (i > 0 && "ticket".equals(kv.substring(0, i))) {
                        tk = URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                    }
                }
            }
            WsTicketService.Ticket t = tickets.consume(tk);
            if (t == null || !"user".equals(t.scope())) return null;
            AppUser tu = userMapper.selectById(t.userId());
            if (tu == null || (tu.getBanned() != null && tu.getBanned() == 1)) return null;
            return tu;
        } catch (Exception e) {
            return null;
        }
    }
}
