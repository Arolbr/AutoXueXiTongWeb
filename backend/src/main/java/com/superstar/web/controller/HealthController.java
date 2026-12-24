package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.service.HealthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** 管理员系统健康监控：首次 HTTP 拉取 + 之后由 AdminSocket 的 health 事件实时推送更新。 */
@RestController
@RequestMapping("/api/admin")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping("/health")
    public Map<String, Object> health(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null || u.getIsAdmin() == null || u.getIsAdmin() != 1
                || !"admin".equals(req.getAttribute("authType"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        return healthService.snapshot();
    }
}
