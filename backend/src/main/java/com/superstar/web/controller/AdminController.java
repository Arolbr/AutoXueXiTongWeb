package com.superstar.web.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.entity.TaskEntity;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.mapper.TaskMapper;
import com.superstar.web.service.ConfigService;
import com.superstar.web.service.TaskService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 管理后台：用户、封禁、配额、AI 配置、全部任务、IP 池。 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AppUserMapper userMapper;
    private final TaskMapper taskMapper;
    private final TaskService taskService;
    private final ConfigService configService;
    private final com.superstar.web.service.CourseService courseService;
    private final com.superstar.web.service.IniBuilder iniBuilder;
    private final com.superstar.web.service.SettingsService settingsService;
    private final com.superstar.web.ws.AdminSocket adminSocket;
    private final com.superstar.web.ws.UserSocket userSocket;
    private final ObjectMapper json = new ObjectMapper();

    public AdminController(AppUserMapper userMapper, TaskMapper taskMapper,
                           TaskService taskService, ConfigService configService,
                           com.superstar.web.service.CourseService courseService,
                           com.superstar.web.service.IniBuilder iniBuilder,
                           com.superstar.web.service.SettingsService settingsService,
                           com.superstar.web.ws.AdminSocket adminSocket,
                           com.superstar.web.ws.UserSocket userSocket) {
        this.userMapper = userMapper;
        this.taskMapper = taskMapper;
        this.taskService = taskService;
        this.configService = configService;
        this.courseService = courseService;
        this.iniBuilder = iniBuilder;
        this.settingsService = settingsService;
        this.adminSocket = adminSocket;
        this.userSocket = userSocket;
    }

    private AppUser admin(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null || u.getIsAdmin() == null || u.getIsAdmin() != 1
                || !"admin".equals(req.getAttribute("authType"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        return u;
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users(HttpServletRequest req) {
        admin(req);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AppUser u : userMapper.selectList(null)) {
            JsonNode ai = configService.get(u.getCxUsername()).path("ai");
            String key = ai.path("api_key").asText("");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", u.getId());
            m.put("account", u.getCxUsername());
            m.put("name", u.getCxName() == null ? "" : u.getCxName());
            m.put("quota", u.getQuota() == null ? 1 : u.getQuota());
            m.put("isAdmin", u.getIsAdmin() != null && u.getIsAdmin() == 1);
            m.put("running", taskService.activeCount(u.getId()) > 0);
            m.put("activeCount", taskService.activeCount(u.getId()));
            m.put("banned", u.getBanned() != null && u.getBanned() == 1);
            m.put("banFlags", u.getBanFlags() == null ? "" : u.getBanFlags());
            m.put("aiModel", ai.path("model").asText(""));
            m.put("aiKeyMasked", key.isEmpty() ? ""
                    : key.substring(0, Math.min(6, key.length())) + "…" + key.substring(Math.max(0, key.length() - 4)));
            m.put("aiConfigured", !key.isBlank());
            out.add(m);
        }
        return out;
    }

    @PutMapping("/users/{id}/quota")
    public Map<String, Object> setQuota(@PathVariable Long id, @RequestBody Map<String, Integer> body,
                                        HttpServletRequest req) {
        admin(req);
        AppUser u = userMapper.selectById(id);
        if (u == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        int quota = body.getOrDefault("quota", 1);
        if (quota < 0) {
            // 负数会让 TaskService 的 "quota > 0" 判断直接失效，等于给了无限并发
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配额不能是负数（0 = 不限制）");
        }
        u.setQuota(Math.min(99, quota));
        userMapper.updateById(u);
        adminSocket.signal("users");
        return Map.of("ok", true, "quota", u.getQuota());
    }

    /** 账号封禁开关。 */
    @PutMapping("/users/{id}/banned")
    public Map<String, Object> setBanned(@PathVariable Long id, @RequestBody Map<String, Boolean> body,
                                         HttpServletRequest req) {
        admin(req);
        AppUser me = admin(req);
        AppUser u = userMapper.selectById(id);
        if (u == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        if (u.getId().equals(me.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能封禁自己（管理员账号）");
        }
        if (u.getIsAdmin() != null && u.getIsAdmin() == 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能封禁管理员账号");
        }
        boolean ban = Boolean.TRUE.equals(body.get("banned"));
        u.setBanned(ban ? 1 : 0);
        userMapper.updateById(u);
        int stopped = 0;
        if (ban) {
            // 封号即刻生效：停掉所有在跑的活，并把这个用户的浏览器踢回登录页
            stopped = taskService.stopAllOf(u.getId());
            userSocket.banned(u.getId());
        }
        adminSocket.signal("users");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("banned", u.getBanned() == 1);
        out.put("stoppedTasks", stopped);
        return out;
    }

    /** 板块级封禁：传 ["quiz","homework"] 这样，也接受 {"flags":[...]}。 */
    @PutMapping("/users/{id}/bans")
    public Map<String, Object> setBans(@PathVariable Long id, @RequestBody JsonNode body,
                                       HttpServletRequest req) {
        admin(req);
        AppUser u = userMapper.selectById(id);
        if (u == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        List<String> flags = new ArrayList<>();
        JsonNode list = body != null && body.isArray() ? body : (body == null ? null : body.get("flags"));
        if (list != null && list.isArray()) {
            for (JsonNode n : list) {
                String v = n.asText("").trim();
                if (!v.isEmpty() && !flags.contains(v)) flags.add(v);
            }
        }
        u.setBanFlags(String.join(",", flags));
        userMapper.updateById(u);
        // 板块封禁：只让运行中任务停掉对应泳道，其它板块继续
        taskService.denyModules(u.getId(), flags);
        adminSocket.signal("users");
        return Map.of("ok", true, "banFlags", u.getBanFlags() == null ? "" : u.getBanFlags());
    }

    /** 查看某人的 AI 配置（仅管理员；Key 只返回掩码，绝不返回完整明文）。 */
    @GetMapping("/users/{id}/config")
    public JsonNode userConfig(@PathVariable Long id, HttpServletRequest req) {
        admin(req);
        AppUser u = userMapper.selectById(id);
        if (u == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        Map<String, Object> view = configService.view(u.getCxUsername());
        ObjectNode out = json.createObjectNode();
        out.put("account", u.getCxUsername());
        out.set("config", json.valueToTree(view.get("config")));
        out.put("aiConfigured", Boolean.TRUE.equals(view.get("aiConfigured")));
        out.put("aiKeyMasked", String.valueOf(view.getOrDefault("aiKeyMasked", "")));
        return out;
    }

    /** 代某个用户拉课程列表（用他自己的学习通 Cookie）。 */
    @GetMapping("/users/{id}/courses")
    public Object userCourses(@PathVariable Long id, HttpServletRequest req) throws Exception {
        admin(req);
        AppUser target = userMapper.selectById(id);
        if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        return courseService.list(target);
    }

    /** 管理员代用户开任务：板块/课程按管理员选的来，配置和 Cookie 用用户自己的。 */
    @PostMapping("/users/{id}/tasks")
    public Object createForUser(@PathVariable Long id,
                                @RequestBody com.fasterxml.jackson.databind.JsonNode body,
                                HttpServletRequest req) {
        admin(req);
        AppUser target = userMapper.selectById(id);
        if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        if (target.getBanned() != null && target.getBanned() == 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该账号已被封禁，无法代开任务");
        }

        // 代开前先确认这个用户的登录态还有效
        if (!taskService.checkCookie(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该用户的登录已失效，请让他在用户端重新登录一次后再代开任务");
        }

        ObjectNode cfg = (ObjectNode) configService.get(target.getCxUsername()).deepCopy();
        if (body.has("courseIds")) cfg.set("course_ids", body.get("courseIds"));
        for (String f : List.of("do_video", "do_document", "do_quiz", "do_homework")) {
            if (body.has(f)) cfg.set(f, body.get(f));
        }
        if (body.has("do_document")) {
            cfg.set("do_audio", body.get("do_document"));
        }

        String bans = target.getBanFlags() == null ? "" : target.getBanFlags();
        for (String mod : List.of("video", "document", "quiz", "homework")) {
            if (bans.contains(mod) && cfg.path("do_" + mod).asBoolean(false)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该用户的 " + mod + " 板块已被封禁");
            }
        }
        boolean needAi = cfg.path("do_quiz").asBoolean(false) || cfg.path("do_homework").asBoolean(false);
        if (needAi && cfg.path("ai").path("api_key").asText("").isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该用户没配 AI Key，只能代开「视频 / 文档」；章节测验和作业需要他先配 Key");
        }

        configService.validateForUse(cfg);
        String ini = iniBuilder.stripApiKey(iniBuilder.build(target.getCxUsername(), cfg, ""));
        Object t = taskService.create(target.getId(), target.getCxUsername(), ini, Integer.MAX_VALUE);
        configService.save(target.getCxUsername(), cfg);
        return t;
    }

    /** 某门课的剩余任务点预览（只统计，不提交）。 */
    @PostMapping("/users/{id}/progress")
    public Object courseProgress(@PathVariable Long id,
                                 @RequestBody Map<String, String> body,
                                 HttpServletRequest req) {
        admin(req);
        AppUser target = userMapper.selectById(id);
        if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        String key = body.getOrDefault("courseKey", "");
        if ("true".equals(String.valueOf(body.getOrDefault("force", "false")))) {
            // 需要改 taskService 里的缓存，这里通过新一次扫描覆盖
            taskService.progressOf(target, key, true);
        }
        Object r = taskService.progressOf(target, key);
        try {
            adminSocket.signal("progress:" + id + ":" + key);   // 其他管理员页实时同步
        } catch (Exception ignored) {
        }
        return r;
    }

    /** 手动清理僵尸 Chrome。 */
    @PostMapping("/chrome/sweep")
    public Map<String, Object> sweep(HttpServletRequest req) {
        admin(req);
        taskService.sweepOrphanChrome();
        return Map.of("ok", true);
    }

    @GetMapping("/settings")
    public Object settings(HttpServletRequest req) {
        admin(req);
        return settingsService.all();
    }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(@RequestBody Map<String, String> body, HttpServletRequest req) {
        admin(req);
        Map<String, String> normalized = settingsService.validateAdminUpdate(body);
        normalized.forEach((k, v) -> {
            settingsService.put(k, v);
            if ("pool_size".equals(k)) {
                try { taskService.setPoolSize(Integer.parseInt(v)); } catch (Exception ignored) { }
            }
        });
        return Map.of("ok", true, "updated", normalized.size());
    }

    @GetMapping("/concurrency")
    public Map<String, Object> concurrency(HttpServletRequest req) {
        admin(req);
        return Map.of("poolSize", taskService.getPoolSize(), "running", taskService.runningCount());
    }

    @PutMapping("/concurrency")
    public Map<String, Object> setConcurrency(@RequestBody Map<String, Integer> body, HttpServletRequest req) {
        admin(req);
        taskService.setPoolSize(body.getOrDefault("poolSize", 2));
        return Map.of("ok", true, "poolSize", taskService.getPoolSize());
    }

    @GetMapping("/queue")
    public List<TaskEntity> queue(HttpServletRequest req) {
        admin(req);
        return taskService.queue();
    }

    @PutMapping("/tasks/{id}/priority")
    public Map<String, Object> setPriority(@PathVariable Long id, @RequestBody Map<String, Integer> body,
                                           HttpServletRequest req) {
        admin(req);
        return Map.of("ok", taskService.setPriority(id, body.getOrDefault("priority", 0)));
    }

    @PutMapping("/tasks/{id}/move")
    public Map<String, Object> move(@PathVariable Long id, @RequestBody Map<String, Integer> body,
                                    HttpServletRequest req) {
        admin(req);
        return Map.of("ok", taskService.move(id, body.getOrDefault("delta", 1)));
    }

    @GetMapping("/tasks")
    public List<Map<String, Object>> tasks(HttpServletRequest req) {
        admin(req);
        Map<Long, String> names = new HashMap<>();
        for (AppUser u : userMapper.selectList(null)) {
            names.put(u.getId(), u.getCxName() == null || u.getCxName().isBlank()
                    ? u.getCxUsername() : u.getCxName());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (TaskEntity t : taskMapper.selectList(
                new QueryWrapper<TaskEntity>().eq("admin_deleted", 0).orderByDesc("id").last("limit 500"))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("userId", t.getUserId());
            m.put("userName", names.getOrDefault(t.getUserId(), "#" + t.getUserId()));
            m.put("account", t.getAccount());
            m.put("status", t.getStatus());
            m.put("proxy", t.getProxy());
            m.put("errorMsg", t.getErrorMsg());
            m.put("createdAt", t.getCreatedAt() == null ? "" : t.getCreatedAt().toString());
            m.put("finishedAt", t.getFinishedAt() == null ? "" : t.getFinishedAt().toString());
            out.add(m);
        }
        return out;
    }

    @GetMapping("/tasks/{id}/events")
    public Object taskEvents(@PathVariable Long id,
                             @RequestParam(required = false) Integer limit,
                             @RequestParam(required = false) Long beforeSeq,
                             HttpServletRequest req) {
        admin(req);
        return taskService.events(id, limit, beforeSeq);
    }

    @DeleteMapping("/tasks/{id}")
    public Map<String, Object> deleteTask(@PathVariable Long id, HttpServletRequest req) {
        admin(req);
        return Map.of("ok", taskService.deleteTaskByAdmin(id));
    }

    @DeleteMapping("/tasks")
    public Map<String, Object> deleteIdle(HttpServletRequest req) {
        admin(req);
        return Map.of("ok", true, "deleted", taskService.deleteIdleTasksByAdmin());
    }

    @PostMapping("/tasks/{id}/stop")
    public Map<String, Object> stopTask(@PathVariable Long id, HttpServletRequest req) {
        admin(req);
        taskService.stop(id);
        return Map.of("ok", true);
    }



}
