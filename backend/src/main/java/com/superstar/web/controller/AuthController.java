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
    @org.springframework.beans.factory.annotation.Value("${superstar.token-ttl-hours:24}")
    private long tokenTtlHours = 24;
    private final com.superstar.web.service.SettingsService settingsService;

    private final LoginService loginService;
    private final AppUserMapper userMapper;
    private final com.superstar.web.service.CookieVault cookieVault;
    private final com.superstar.web.service.TokenHashService tokenHashService;
    private final com.superstar.web.service.SmsCaptchaService smsCaptchaService;
    private final com.superstar.web.service.PublicRateLimiter rateLimiter;
    private final com.superstar.web.service.ClientIpResolver clientIpResolver;
    private final ObjectMapper json = new ObjectMapper();

    public AuthController(LoginService loginService, AppUserMapper userMapper,
                          com.superstar.web.service.SettingsService settingsService,
                          com.superstar.web.service.CookieVault cookieVault,
                          com.superstar.web.service.TokenHashService tokenHashService,
                          com.superstar.web.service.SmsCaptchaService smsCaptchaService,
                          com.superstar.web.service.PublicRateLimiter rateLimiter,
                          com.superstar.web.service.ClientIpResolver clientIpResolver) {
        this.loginService = loginService;
        this.userMapper = userMapper;
        this.settingsService = settingsService;
        this.cookieVault = cookieVault;
        this.tokenHashService = tokenHashService;
        this.smsCaptchaService = smsCaptchaService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body, jakarta.servlet.http.HttpServletRequest request) throws Exception {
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
        String id = loginService.start(username, body.getOrDefault("password", ""), clientIp(request));
        return Map.of("loginId", id, "wsTicket", loginService.wsTicket(id));
    }

    @PostMapping("/captcha")
    public Map<String, Object> captcha(@RequestBody Map<String, String> body) {
        return Map.of("ok", loginService.sendCaptcha(body.getOrDefault("loginId", ""),
                                                      body.getOrDefault("value", "")));
    }

    // ------------------------------------------------------------ 手机验证码登录（仅普通用户） ----
    @PostMapping("/sms/start")
    public Map<String, Object> smsStart(@RequestBody Map<String, String> body, jakarta.servlet.http.HttpServletRequest request) throws Exception {
        if ("admin".equals(body.get("mode"))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "管理员登录仅支持账号密码");
        }
        String phone = body.getOrDefault("phone", "").trim();
        if (!phone.matches("^1\\d{10}$")) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请输入正确的 11 位手机号");
        }
        AppUser existing = userMapper.selectOne(
                new QueryWrapper<AppUser>().eq("cx_username", phone).last("limit 1"));
        if (existing != null && existing.getBanned() != null && existing.getBanned() == 1) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "该账号已被管理员封禁");
        }
        String id = loginService.startSms(phone, clientIp(request));
        return Map.of("loginId", id, "wsTicket", loginService.wsTicket(id));
    }

    @PostMapping("/sms/send")
    public Map<String, Object> smsSend(@RequestBody Map<String, String> body) {
        String id = body.getOrDefault("loginId", "");
        if (id.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "登录会话不存在，请重新获取验证码");
        }
        loginService.checkSmsRate(id);
        return Map.of("ok", loginService.sendSms(id, body.getOrDefault("validate", "")));
    }

    /** 新建学习通官方点选验证挑战（由后端代理官方协议，前端只负责显示图片与收集点击坐标） */
    @PostMapping("/sms/captcha/new")
    public Map<String, Object> smsCaptchaNew(jakarta.servlet.http.HttpServletRequest request) throws Exception {
        String ip = clientIp(request);
        if (rateLimiter.isBanned("ban:sms-captcha:" + ip)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证操作过于频繁，请稍后再试");
        }
        boolean allowed = rateLimiter.allow("rl:sms-captcha:new:ip:" + ip, 5, 60_000L)
                && rateLimiter.allow("rl:sms-captcha:new:global", 150, 60_000L);
        if (!allowed) {
            org.slf4j.LoggerFactory.getLogger(AuthController.class)
                    .warn("[security] captcha-new rate limited ip={}", ip);
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "获取验证码太频繁，请一分钟后再试");
        }
        String origin = request.getHeader("Origin");
        String referer;
        if (origin != null && origin.matches("^https?://[A-Za-z0-9._:\\-]+$")) {
            referer = origin + "/";
        } else {
            String host = request.getHeader("Host");
            referer = request.getScheme() + "://" + (host == null ? "localhost" : host) + "/";
        }
        try {
            return smsCaptchaService.create(referer);
        } catch (IllegalStateException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
        }
    }

    /** 提交点选坐标，成功后返回学习通 validate，前端再调用 /sms/send */
    @PostMapping("/sms/captcha/verify")
    public Map<String, Object> smsCaptchaVerify(@RequestBody JsonNode body, jakarta.servlet.http.HttpServletRequest request) {
        String ip = clientIp(request);
        if (rateLimiter.isBanned("ban:sms-captcha:" + ip)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证失败次数过多，请稍后再试");
        }
        boolean allowed = rateLimiter.allow("rl:sms-captcha:verify:ip:" + ip, 15, 60_000L)
                && rateLimiter.allow("rl:sms-captcha:verify:global", 180, 60_000L);
        if (!allowed) {
            rateLimiter.ban("ban:sms-captcha:" + ip, 120_000L);
            org.slf4j.LoggerFactory.getLogger(AuthController.class)
                    .warn("[security] captcha-verify rate limited ip={}", ip);
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "验证请求过于频繁，请稍后再试");
        }
        String id = body.path("challengeId").asText("");
        java.util.List<int[]> clicks = new java.util.ArrayList<>();
        JsonNode arr = body.path("clicks");
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                clicks.add(new int[]{n.path("x").asInt(-1), n.path("y").asInt(-1)});
            }
        }
        Map<String, Object> result = smsCaptchaService.verify(id, clicks);
        boolean ok = Boolean.TRUE.equals(result.get("ok"));
        if (ok) {
            rateLimiter.clear("rl:sms-captcha:fail:" + ip);
        } else if (Boolean.TRUE.equals(result.get("refresh"))) {
            rateLimiter.recordFailure("rl:sms-captcha:fail:" + ip, "ban:sms-captcha:" + ip,
                    8, 600_000L, 600_000L);
            org.slf4j.LoggerFactory.getLogger(AuthController.class)
                    .warn("[security] captcha verify failed ip={} msg={}", ip, result.get("error"));
        }
        return result;
    }

    @PostMapping("/sms/verify")
    public Map<String, Object> smsVerify(@RequestBody Map<String, String> body) {
        String id = body.getOrDefault("loginId", "");
        if (id.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "登录会话不存在，请重新获取验证码");
        }
        // 服务端短信验证码尝试限制（按会话最多 5 次、最小间隔 500ms，超限销毁会话）
        loginService.checkSmsVerifyAllowed(id);
        return Map.of("ok", loginService.verifySms(id, body.getOrDefault("code", "")));
    }

    // ------------------------------------------------------------ 扫码登录（仅普通用户） ----
    @PostMapping("/qr/start")
    public Map<String, Object> qrStart(@RequestBody(required = false) Map<String, String> body, jakarta.servlet.http.HttpServletRequest request) throws Exception {
        if (body != null && "admin".equals(body.get("mode"))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "管理员登录仅支持账号密码");
        }
        String id = loginService.startQr(clientIp(request));
        return Map.of("loginId", id, "wsTicket", loginService.wsTicket(id));
    }

    @PostMapping("/cancel")
    public Map<String, Object> cancel(@RequestBody Map<String, String> body) {
        loginService.cancel(body.getOrDefault("loginId", ""));
        return Map.of("ok", true);
    }

    /** 登出：清除当前账号的普通/管理员 Token 与过期时间（该账号其它已签发旧 Token 同样立即失效）。 */
    @PostMapping("/logout")
    public Map<String, Object> logout(jakarta.servlet.http.HttpServletRequest request) {
        String raw = request.getHeader("X-Token");
        if (raw == null || raw.isBlank()) return Map.of("ok", true);
        String digest = com.superstar.web.service.TokenHashService.hash(raw.trim());
        AppUser u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("token", digest).last("limit 1"));
        if (u == null) {
            u = userMapper.selectOne(new QueryWrapper<AppUser>().eq("admin_token", digest).last("limit 1"));
        }
        if (u != null) {
            userMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<AppUser>()
                    .eq("id", u.getId())
                    .set("token", null).set("admin_token", null)
                    .set("token_expires_at", null).set("admin_token_expires_at", null));
            org.slf4j.LoggerFactory.getLogger(AuthController.class)
                    .info("[security] logout uid={}", u.getId());
        }
        return Map.of("ok", true);
    }

    @PostMapping("/status")
    public JsonNode status(@RequestBody Map<String, String> body) throws Exception {
        String id = body.getOrDefault("loginId", "");
        String mode = body.getOrDefault("mode", "user");
        // 管理员登录入口只允许账号密码方式，防止用验证码/扫码会话换取管理员 token
        String method = loginService.methodOf(id);
        if ("admin".equals(mode) && method != null && !"password".equals(method)) {
            return json.createObjectNode().put("ok", false).put("error", "管理员登录仅支持账号密码");
        }
        JsonNode res = loginService.status(id);
        if (!res.path("ok").asBoolean(false)) {
            // 失败/等待中的响应同样做脱敏：绝不把 Python traceback/detail、内部路径或 cookies 返回给浏览器
            return publicCopy(res);
        }
        if (res.path("ok").asBoolean(false)) {
            // 扫码登录拿到的是 Chaoxing uid，没有手机号：优先按已有账号的 cx_uid 找回 cx_username
            String uname = res.path("username").asText("").trim();
            if (uname.isBlank()) {
                String uid = res.path("uid").asText("").trim();
                AppUser byUid = uid.isBlank() ? null : userMapper.selectOne(
                        new QueryWrapper<AppUser>().eq("cx_uid", uid).last("limit 1"));
                if (byUid != null) {
                    uname = byUid.getCxUsername();
                } else if (!uid.isBlank()) {
                    uname = "qr_" + uid;
                }
                if (res instanceof ObjectNode && !uname.isBlank()) {
                    ((ObjectNode) res).put("username", uname);
                }
            }
            AppUser existing = null;
            if (!uname.isBlank()) {
                existing = userMapper.selectOne(
                        new QueryWrapper<AppUser>().eq("cx_username", uname).last("limit 1"));
                if (existing != null && existing.getBanned() != null && existing.getBanned() == 1) {
                    loginService.close(id);
                    return json.createObjectNode().put("ok", false).put("error", "该账号已被管理员封禁");
                }
            }
            if ("admin".equals(mode)) {
                String dbAdmin = settingsService.get("admin_account", "");
                String effectiveAdmin = dbAdmin != null && !dbAdmin.isBlank()
                        ? dbAdmin.trim()
                        : (adminAccount == null ? "" : adminAccount.trim());
                boolean adminAllowed = !uname.isBlank() && (!effectiveAdmin.isBlank()
                        ? effectiveAdmin.equals(uname)
                        : (existing != null && existing.getIsAdmin() != null && existing.getIsAdmin() == 1));
                if (!adminAllowed) {
                    loginService.close(id);
                    return json.createObjectNode().put("ok", false).put("error", "仅管理员账号可使用管理端登录");
                }
            }
            // 登录结果重放：第一次 status 已生成 token 并写入缓存，重复查询直接返回同一个 token，避免再次轮换
            if (res.hasNonNull("token") && !res.path("token").asText("").isBlank()) {
                return res;
            }
            String token = upsert(res, "admin".equals(mode), resolveDeviceKey(body.get("device")));
            ((ObjectNode) res).put("token", token);
            // cookies 已由 upsert 加密写入账号；不回传给浏览器，同时去掉任何内部调试字段
            ((ObjectNode) res).remove(java.util.List.of("cookies", "detail", "traceback", "stack"));
            loginService.remember(id, res, method);   // 先记结果和登录方式，再关会话：前端重复查询不会 404
            loginService.close(id);
        }
        return res;
    }

    /** 每个请求各自解析设备标识，绝不放进单例 Controller 的成员变量（避免并发登录串号）。 */
    private String resolveDeviceKey(String fromBody) {
        String dev = fromBody;
        if (dev == null || dev.isBlank()) {
            try {
                dev = ((jakarta.servlet.http.HttpServletRequest) org.springframework.web.context.request.RequestContextHolder
                        .currentRequestAttributes().resolveReference("request")).getHeader("X-Device");
            } catch (Exception ignored) {
            }
        }
        return (dev == null || dev.isBlank()) ? "unknown" : dev.trim();
    }

    /** 解析真实客户端 IP：仅受信任本机反向代理（ngrok）转发的 X-Forwarded-For 才生效。 */
    private String clientIp(jakarta.servlet.http.HttpServletRequest req) {
        try {
            String ip = clientIpResolver.resolve(req);
            return ip == null || ip.isBlank() ? "unknown" : ip;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String upsert(JsonNode res, boolean adminMode, String deviceKey) throws Exception {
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
        JsonNode cookies = res.path("cookies");
        u.setCxCookies(cookieVault.seal(cookies.isObject() ? cookies.toString() : "{}"));
        // ---- Token 规则 ----
        // 数据库只保存 SHA-256 摘要：每次新的登录/扫码/短信完成都生成新的 256 bit 随机 Token，
        // 覆盖旧摘要使旧会话失效；登录结果重放由 status 的 token 缓存处理，不会重复轮换。
        String dev = (deviceKey == null ? "" : deviceKey.trim());
        boolean devKnown = !dev.isEmpty() && !"unknown".equals(dev);
        String fresh = com.superstar.web.service.TokenHashService.newToken();
        if (devKnown) u.setDeviceId(dev);
        String digest = com.superstar.web.service.TokenHashService.hash(fresh);
        java.time.LocalDateTime tokenExpires = LocalDateTime.now().plusHours(Math.max(1, tokenTtlHours));
        if (adminMode) {
            u.setAdminToken(digest);
            u.setAdminTokenExpiresAt(tokenExpires);
        } else {
            u.setToken(digest);
            u.setTokenExpiresAt(tokenExpires);
        }
        u.setLastLoginAt(LocalDateTime.now());
        if (u.getId() == null) userMapper.insert(u); else userMapper.updateById(u);
        return fresh;
    }

    private JsonNode publicCopy(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            ObjectNode copy = obj.deepCopy();
            copy.remove(java.util.List.of("detail", "traceback", "stack", "cookies"));
            return copy;
        }
        return node;
    }
}
