package com.superstar.web.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.superstar.web.entity.AppUser;
import com.superstar.web.service.ConfigService;
import com.superstar.web.service.SettingsSchema;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 高级设置：schema + 读写（值存在本人配置的 adv 节点里）。 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SettingsSchema schema;
    private final ConfigService configService;

    public SettingsController(SettingsSchema schema, ConfigService configService) {
        this.schema = schema;
        this.configService = configService;
    }

    @GetMapping("/schema")
    public List<Map<String, Object>> schema() {
        return schema.list();
    }

    @GetMapping
    public Map<String, Object> get(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return Map.of("adv", configService.get(u.getCxUsername()).path("adv"));
    }

    @PutMapping
    public Map<String, Object> save(@RequestBody JsonNode body, HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        var cfg = (com.fasterxml.jackson.databind.node.ObjectNode) configService.get(u.getCxUsername());
        cfg.set("adv", body.path("adv"));
        configService.save(u.getCxUsername(), cfg);
        return Map.of("ok", true);
    }
}
