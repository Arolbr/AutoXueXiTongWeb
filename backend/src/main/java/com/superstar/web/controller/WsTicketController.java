package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.entity.TaskEntity;
import com.superstar.web.mapper.TaskMapper;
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
    private final TaskMapper taskMapper;

    public WsTicketController(WsTicketService tickets, TaskMapper taskMapper) {
        this.tickets = tickets;
        this.taskMapper = taskMapper;
    }

    @PostMapping("/ticket")
    public Map<String, Object> issue(@RequestBody(required = false) Map<String, Object> body,
                                     HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        String scope = body == null ? "task" : String.valueOf(body.getOrDefault("scope", "task"));
        String authType = String.valueOf(req.getAttribute("authType"));
        Long taskId = null;
        if (body != null && body.get("taskId") != null) {
            taskId = Long.valueOf(String.valueOf(body.get("taskId")));
        }
        if (!"task".equals(scope) && !"admin".equals(scope) && !"user".equals(scope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的 WebSocket 票据类型");
        }
        if ("user".equals(scope) && !"user".equals(authType)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "用户通道需要用户令牌");
        }
        if ("admin".equals(scope) && (!"admin".equals(authType) || u.getIsAdmin() == null || u.getIsAdmin() != 1)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        if ("task".equals(scope)) {
            if (taskId == null || taskId <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少 taskId");
            }
            TaskEntity t = taskMapper.selectById(taskId);
            if (t == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在");
            boolean admin = "admin".equals(authType) && u.getIsAdmin() != null && u.getIsAdmin() == 1;
            if (!admin && !"user".equals(authType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该任务");
            }
            if (!admin && (t.getUserId() == null || !t.getUserId().equals(u.getId()))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该任务");
            }
        } else {
            taskId = null;   // user/admin 通道的票据不携带任务归属
        }
        return Map.of("ticket", tickets.issue(u.getId(), taskId, scope));
    }
}
