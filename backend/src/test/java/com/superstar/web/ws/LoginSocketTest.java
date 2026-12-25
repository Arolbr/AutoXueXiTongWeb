package com.superstar.web.ws;

import com.superstar.web.service.WsMetrics;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 安全评估报告 L-03 回归：登录 WS 推送/缓存不包含 cookies/detail，forget 后不再补发旧事件。 */
class LoginSocketTest {
    @Test
    void broadcastStripsSensitiveFieldsAndForgetClearsCache() throws Exception {
        LoginSocket socket = new LoginSocket(new WsMetrics());
        socket.broadcast("room1", "{\"type\":\"qr\",\"ok\":true,\"cookies\":{\"sid\":\"secret\"},\"detail\":\"trace at C:/x\"}");
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn("sid-1");
        when(s.isOpen()).thenReturn(true);
        when(s.getUri()).thenReturn(new URI("ws://localhost/ws/login/room1"));
        socket.afterConnectionEstablished(s);
        ArgumentCaptor<TextMessage> cap = ArgumentCaptor.forClass(TextMessage.class);
        verify(s).sendMessage(cap.capture());
        String payload = cap.getValue().getPayload();
        assertTrue(payload.contains("\"type\":\"qr\""));
        assertFalse(payload.contains("secret"));
        assertFalse(payload.contains("cookies"));
        assertFalse(payload.contains("detail"));
        assertFalse(payload.contains("trace at"));

        socket.forget("room1");
        WebSocketSession late = mock(WebSocketSession.class);
        when(late.getId()).thenReturn("sid-2");
        when(late.isOpen()).thenReturn(true);
        when(late.getUri()).thenReturn(new URI("ws://localhost/ws/login/room1"));
        socket.afterConnectionEstablished(late);
        verify(late, never()).sendMessage(any());
    }
}
