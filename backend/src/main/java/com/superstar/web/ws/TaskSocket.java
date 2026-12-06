package com.superstar.web.ws;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.entity.TaskEntity;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.mapper.TaskMapper;
import com.superstar.web.service.WsTicketService;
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
 * 单个任务的实时事件流：/ws/task/{id}?token=xxx
 *
 * 以前这条通道是裸的——只要知道任务 id，谁连上都能看别人的刷课日志。
 * 现在握手要 token，并且要求「这条任务属于你」（管理员放行）。
 */
@Component
public class TaskSocket extends TextWebSocketHandler {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(TaskSocket.class);

    private static final CloseStatus UNAUTHORIZED = new CloseStatus(4401, "unauthorized");
    private static final CloseStatus FORBIDDEN = new CloseStatus(4403, "forbidden");

    private final Map<Long, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();
    /** 会话 -> 任务 id（断开时按这个移除，不依赖已关闭会话的 URI） */
    private final Map<WebSocketSession, Long> owner = new ConcurrentHashMap<>();

    private final TaskMapper taskMapper;
    private final AppUserMapper userMapper;
    private final WsTicketService tickets;

    public TaskSocket(TaskMapper taskMapper, AppUserMapper userMapper, WsTicketService tickets) {
        this.taskMapper = taskMapper;
        this.userMapper = userMapper;
        this.tickets = tickets;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Long taskId = taskId(session);
        if (taskId == null || taskId <= 0) {
            close(session, FORBIDDEN);
            return;
        }
        AppUser u = userOf(session);
        if (u == null) {
            log.warn("WS-AUTH 失败：ticket/token 无效 task={}", taskId);
            close(session, UNAUTHORIZED);
            return;
        }
        if (!allowed(taskId, u)) {
            log.warn("WS-AUTH 无权限 task={} user={} admin={}", taskId, u.getId(), u.getIsAdmin());
            close(session, FORBIDDEN);
            return;
        }
        owner.put(session, taskId);
        rooms.computeIfAbsent(taskId, k -> ConcurrentHashMap.newKeySet()).add(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long taskId = owner.remove(session);
        if (taskId == null) return;
        Set<WebSocketSession> set = rooms.get(taskId);
        if (set != null) {
            set.remove(session);
            if (set.isEmpty()) rooms.remove(taskId);
        }
    }

    public void broadcast(Long taskId, String payload) {
        Set<WebSocketSession> set = rooms.get(taskId);
        if (set == null) return;
        for (WebSocketSession s : set) {
            try {
                if (s.isOpen()) s.sendMessage(new TextMessage(payload));
            } catch (Exception ignored) {
            }
        }
    }

    private boolean allowed(Long taskId, AppUser u) {
        try {
            TaskEntity t = taskMapper.selectById(taskId);
            if (t == null) return false;
            boolean admin = u.getIsAdmin() != null && u.getIsAdmin() == 1;
            if (admin) return true;
            return t.getUserId() != null && t.getUserId().equals(u.getId());
        } catch (Exception e) {
            return false;
        }
    }

    private void close(WebSocketSession session, CloseStatus status) {
        log.warn("WS-CLOSE code={} reason={} uri={}", status.getCode(), status.getReason(),
                session.getUri());
        try {
            session.close(status);
        } catch (Exception ignored) {
        }
    }

    private Long taskId(WebSocketSession session) {
        String path = session.getUri() == null ? "" : session.getUri().getPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private AppUser userOf(WebSocketSession session) {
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
            // 一次性 ticket 优先（前端用 /api/ws/ticket 换取，URL 不暴露长期 token）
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
                if (tu != null && (tu.getBanned() == null || tu.getBanned() != 1)) {
                    return tu;
                }
            }

            if (token == null || token.isBlank()) return null;
            AppUser u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("token", token).last("limit 1"));
            if (u == null) return null;
            if (u.getBanned() != null && u.getBanned() == 1) return null;
            return u;
        } catch (Exception e) {
            return null;
        }
    }
}
