package com.superstar.web.config;

import com.superstar.web.ws.AdminSocket;
import com.superstar.web.ws.LoginSocket;
import com.superstar.web.ws.TaskSocket;
import com.superstar.web.ws.UserSocket;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final TaskSocket socket;
    private final LoginSocket loginSocket;
    private final AdminSocket adminSocket;
    private final UserSocket userSocket;
    private final LoginHandshakeInterceptor loginHandshakeInterceptor;
    /** 允许跨域连接的来源模式；同源连接由 Spring 自动放行（含局域网 IP / 反向代理域名）。 */
    @org.springframework.beans.factory.annotation.Value("${superstar.ws-allowed-origin-patterns:http://localhost:[*],http://127.0.0.1:[*],https://localhost:[*],https://127.0.0.1:[*],https://*.ngrok-free.dev,https://*.ngrok-free.app,https://*.ngrok.app,https://*.ngrok.io}")
    private String allowedOriginPatterns;

    public WebSocketConfig(TaskSocket socket, LoginSocket loginSocket, AdminSocket adminSocket,
                           UserSocket userSocket, LoginHandshakeInterceptor loginHandshakeInterceptor) {
        this.socket = socket;
        this.loginSocket = loginSocket;
        this.adminSocket = adminSocket;
        this.userSocket = userSocket;
        this.loginHandshakeInterceptor = loginHandshakeInterceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] patterns = java.util.Arrays.stream((allowedOriginPatterns == null ? "" : allowedOriginPatterns).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
        if (patterns.length == 0) patterns = new String[]{"http://localhost:[*]", "http://127.0.0.1:[*]"};
        // 注意：不设置 "*"。跨域白名单来自配置，同源连接（含局域网访问）由 Spring 的 OriginHandshakeInterceptor 自动允许。
        registry.addHandler(socket, "/ws/task/*").setAllowedOriginPatterns(patterns);
        registry.addHandler(loginSocket, "/ws/login/*").addInterceptors(loginHandshakeInterceptor).setAllowedOriginPatterns(patterns);
        registry.addHandler(adminSocket, "/ws/admin").setAllowedOriginPatterns(patterns);
        registry.addHandler(userSocket, "/ws/user").setAllowedOriginPatterns(patterns);
    }
}
