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

    public WebSocketConfig(TaskSocket socket, LoginSocket loginSocket, AdminSocket adminSocket,
                           UserSocket userSocket) {
        this.socket = socket;
        this.loginSocket = loginSocket;
        this.adminSocket = adminSocket;
        this.userSocket = userSocket;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/ws/task/*").setAllowedOriginPatterns("*");
        registry.addHandler(loginSocket, "/ws/login/*").setAllowedOriginPatterns("*");
        registry.addHandler(adminSocket, "/ws/admin").setAllowedOriginPatterns("*");
        registry.addHandler(userSocket, "/ws/user").setAllowedOriginPatterns("*");
    }
}
