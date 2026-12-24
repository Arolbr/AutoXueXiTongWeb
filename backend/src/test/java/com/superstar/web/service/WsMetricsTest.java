package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WsMetricsTest {
    private WebSocketSession session(String id) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(id);
        return s;
    }

    @Test
    void countsConnectionsByChannelAndDistinctOnlineUsers() {
        WsMetrics m = new WsMetrics();
        WebSocketSession u1a = session("u1a"), u1b = session("u1b"), u2 = session("u2"), adm = session("adm"), task = session("task");
        m.opened("user", u1a, 1L);
        m.opened("user", u1b, 1L);     // 同一用户多标签页
        m.opened("task", task, 1L);    // 同一用户任务通道
        m.opened("user", u2, 2L);
        m.opened("admin", adm, null);
        m.opened("user", u1a, 1L);     // 幂等，不重复计数
        Map<String, Object> snap = m.snapshot();
        assertEquals(5, snap.get("total"));
        assertEquals(3, snap.get("user"));
        assertEquals(1, snap.get("admin"));
        assertEquals(1, snap.get("task"));
        assertEquals(2, snap.get("onlineUsers"));
        m.closed("user", u1a);
        assertEquals(2, m.snapshot().get("onlineUsers"));   // 用户1还有另一个标签页+任务通道
        m.closed("task", task);
        assertEquals(2, m.snapshot().get("onlineUsers"));   // 用户1还有另一个标签页
        m.closed("user", u1b);
        assertEquals(1, m.snapshot().get("onlineUsers"));
        m.closed("user", u2);
        assertEquals(0, m.snapshot().get("onlineUsers"));
        m.closed("user", u1a);         // 重复关闭不变成负数
        assertEquals(0, m.snapshot().get("onlineUsers"));
    }
}
