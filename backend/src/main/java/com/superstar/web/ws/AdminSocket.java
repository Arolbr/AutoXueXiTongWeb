package com.superstar.web.ws;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.superstar.web.service.WsTicketService;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 管理端实时通道。
 *
 * 只推「哪块数据变了」这个事实，不推数据本身：
 * 数据仍以 REST 为准，前端收到信号后重新拉一次，
 * 这样不用维护两份真源，也不会把整张表塞进 WebSocket 帧里。
 *
 * 鉴权走握手 query：/ws/admin?token=xxx，非管理员连接直接 4403 拒绝。
 */
@Component
public class AdminSocket extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(AdminSocket.class);
    private static final CloseStatus FORBIDDEN = new CloseStatus(4403, "admin only");

    private final AppUserMapper userMapper;
    private final WsTicketService tickets;
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();

    public AdminSocket(AppUserMapper userMapper, WsTicketService tickets) {
        this.userMapper = userMapper;
        this.tickets = tickets;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        if (adminOf(session) == null) {
            try {
                session.close(FORBIDDEN);
            } catch (Exception ignored) {
            }
            return;
        }
        sessions.add(session);
        send(session, "{\"type\":\"ready\"}");
        log.debug("管理端实时通道已连接，当前 {} 个", sessions.size());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
    }

    /** scope: users / queue / tasks / ips — 前端按需合并刷新。 */
    public void signal(String scope) {
        if (sessions.isEmpty()) return;
        String payload = "{\"type\":\"change\",\"scope\":\"" + scope + "\"}";
        for (WebSocketSession s : sessions) send(s, payload);
    }

    private void send(WebSocketSession s, String text) {
        try {
            if (s.isOpen()) s.sendMessage(new TextMessage(text));
        } catch (Exception ignored) {
        }
    }

    private AppUser adminOf(WebSocketSession session) {
        try {
            String query = session.getUri() == null ? "" : session.getUri().getQuery();
            String token = null;
            if (query != null && !query.isBlank()) {
                for (String kv : query.split("&")) {
                    int i = kv.indexOf('=');
                    if (i > 0 && "token".equals(kv.substring(0, i))) {
                        token = URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                    }
                }
            }
            // 先看一次性 ticket
            try {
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
                if (t != null) {
                    AppUser tu = userMapper.selectById(t.userId());
                    if (tu != null && "admin".equals(t.scope())
                            && tu.getIsAdmin() != null && tu.getIsAdmin() == 1) return tu;
                }
            } catch (Exception ignored) {
            }
            if (token == null || token.isBlank()) return null;
            AppUser u = userMapper.selectOne(new QueryWrapper<AppUser>()
                    .eq("token", token).or().eq("admin_token", token).last("limit 1"));
            if (u == null) return null;
            if (u.getIsAdmin() == null || u.getIsAdmin() != 1) return null;
            if (u.getBanned() != null && u.getBanned() == 1) return null;
            return u;
        } catch (Exception e) {
            return null;
        }
    }
}
