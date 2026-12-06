package com.superstar.web.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.LoginService;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    /** 唯一管理员账号（可在 application.yml 覆盖） */
    @org.springframework.beans.factory.annotation.Value("${superstar.admin-account:}")
    private String adminAccount;   // yml 兜底；优先用数据库 sys_setting
    private final com.superstar.web.service.SettingsService settingsService;

    private final LoginService loginService;
    private final AppUserMapper userMapper;
    private final ObjectMapper json = new ObjectMapper();

    public AuthController(LoginService loginService, AppUserMapper userMapper, com.superstar.web.service.SettingsService settingsService) {
        this.loginService = loginService;
        this.userMapper = userMapper;
        this.settingsService = settingsService;
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body) throws Exception {
        String username = body.getOrDefault("username", "").trim();
        String password = body.getOrDefault("password", "");
        if (username.isBlank() || password.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请填写账号和密码");
        }
        // 封禁优先：被封的账号连登录都不允许（不然登录进去也只是处处 403）
        AppUser existing = userMapper.selectOne(
                new QueryWrapper<AppUser>().eq("cx_username", username).last("limit 1"));
        if (existing != null && existing.getBanned() != null && existing.getBanned() == 1) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "该账号已被管理员封禁");
        }
        String id = loginService.start(username, body.getOrDefault("password", ""));
        return Map.of("loginId", id);
    }

    @PostMapping("/captcha")
    public Map<String, Object> captcha(@RequestBody Map<String, String> body) {
        return Map.of("ok", loginService.sendCaptcha(body.getOrDefault("loginId", ""),
                                                      body.getOrDefault("value", "")));
    }

    @PostMapping("/status")
    public JsonNode status(@RequestBody Map<String, String> body) throws Exception {
        String id = body.getOrDefault("loginId", "");
        JsonNode res = loginService.status(id);
        if (res.path("ok").asBoolean(false)) {
            String token = upsert(res, "admin".equals(body.get("mode")));
            ((ObjectNode) res).put("token", token);
            loginService.close(id);
        }
        return res;
    }

    private String upsert(JsonNode res, boolean adminMode) throws Exception {
        String username = res.path("username").asText("");
        if (username.isBlank()) username = res.path("name").asText("");
        AppUser u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("cx_username", username));
        if (u == null) {
            u = new AppUser();
            u.setCxUsername(username);
            u.setQuota(1);
            u.setCreatedAt(LocalDateTime.now());
        }
        // 管理员有且只有一个：账号匹配才是管理员，其他人一律降为普通用户
        // 管理员账号：优先用数据库 sys_setting，其次 yml 兜底；两者都空则不动现状
        String dbAdmin = settingsService.get("admin_account", "");
        String effectiveAdmin = dbAdmin != null && !dbAdmin.isBlank()
                ? dbAdmin.trim()
                : (adminAccount == null ? "" : adminAccount.trim());
        if (!effectiveAdmin.isEmpty()) {
            u.setIsAdmin(effectiveAdmin.equals(u.getCxUsername()) ? 1 : 0);
        } else if (u.getIsAdmin() == null) {
            u.setIsAdmin(0);
        }
        u.setCxName(res.path("name").asText(""));
        u.setCxUid(res.path("uid").asText(""));
        u.setCxCookies(json.writeValueAsString(res.path("cookies")));
        String fresh = UUID.randomUUID().toString().replace("-", "");
        if (adminMode) u.setAdminToken(fresh); else u.setToken(fresh);
        u.setLastLoginAt(LocalDateTime.now());
        if (u.getId() == null) userMapper.insert(u); else userMapper.updateById(u);
        return adminMode ? u.getAdminToken() : u.getToken();
    }
}
