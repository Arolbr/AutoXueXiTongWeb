package com.superstar.web.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.superstar.web.entity.AppUser;
import com.superstar.web.service.ConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final ConfigService service;

    public ConfigController(ConfigService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Object> get(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        Map<String, Object> out = new HashMap<>(service.view(u.getCxUsername()));
        // 被封禁的板块要让前端知道，否则用户勾了半天、点开始才被拒
        out.put("banFlags", u.getBanFlags() == null ? "" : u.getBanFlags().trim());
        return out;
    }

    @PutMapping
    public Map<String, Object> save(@RequestBody JsonNode body, HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (body == null || !body.isObject()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "配置必须是 JSON 对象");
        }
        service.merge(u.getCxUsername(), body);
        return Map.of("ok", true);
    }
}
