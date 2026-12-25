package com.superstar.web.config;

import com.superstar.web.service.LoginService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 登录 WebSocket 握手鉴权：必须提供随 /api/auth/* 启动响应下发的短期高熵 wsTicket，只有 loginId 不能订阅。 */
@Component
public class LoginHandshakeInterceptor implements HandshakeInterceptor {

    private final ObjectProvider<LoginService> loginServiceProvider;

    public LoginHandshakeInterceptor(ObjectProvider<LoginService> loginServiceProvider) {
        this.loginServiceProvider = loginServiceProvider;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        LoginService service = loginServiceProvider.getIfAvailable();
        if (service == null) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        String path = request.getURI().getPath();
        String prefix = "/ws/login/";
        String loginId = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
        if (loginId.isBlank() || loginId.contains("/")) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        String query = request.getURI().getRawQuery();
        String ticket = "";
        if (query != null && !query.isBlank()) {
            for (String kv : query.split("&")) {
                int i = kv.indexOf('=');
                if (i > 0 && "ticket".equals(kv.substring(0, i))) {
                    try { ticket = URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8); }
                    catch (Exception ignored) { }
                }
            }
        }
        if (!service.validateLoginWs(loginId, ticket)) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }
}
