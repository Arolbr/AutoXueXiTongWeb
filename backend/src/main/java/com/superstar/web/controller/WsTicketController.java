package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.service.WsTicketService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** 换 WebSocket 一次性票据。 */
@RestController
@RequestMapping("/api/ws")
public class WsTicketController {

    private final WsTicketService tickets;

    public WsTicketController(WsTicketService tickets) {
        this.tickets = tickets;
    }

    @PostMapping("/ticket")
    public Map<String, Object> issue(@RequestBody(required = false) Map<String, Object> body,
                                     HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        String scope = body == null ? "task" : String.valueOf(body.getOrDefault("scope", "task"));
        Long taskId = null;
        if (body != null && body.get("taskId") != null) {
            taskId = Long.valueOf(String.valueOf(body.get("taskId")));
        }
        if ("admin".equals(scope) && (u.getIsAdmin() == null || u.getIsAdmin() != 1)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        return Map.of("ticket", tickets.issue(u.getId(), taskId, scope));
    }
}
