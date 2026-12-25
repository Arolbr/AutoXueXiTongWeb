package com.superstar.web.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.entity.AppUser;
import com.superstar.web.entity.TaskEntity;
import com.superstar.web.entity.TaskEvent;
import com.superstar.web.service.ConfigService;
import com.superstar.web.service.IniBuilder;
import com.superstar.web.service.TaskService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService service;
    private final ConfigService configService;
    private final IniBuilder iniBuilder;

    public TaskController(TaskService service, ConfigService configService, IniBuilder iniBuilder) {
        this.service = service;
        this.configService = configService;
        this.iniBuilder = iniBuilder;
    }

    /** 结构化建任务：{courseIds:[], do_video, do_document, do_quiz, do_homework} */
    @PostMapping
    public TaskEntity create(@RequestBody JsonNode body, HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u.getBanned() != null && u.getBanned() == 1) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "该账号已被管理员封禁，无法创建任务");
        }
        ObjectNode cfg = (ObjectNode) configService.get(u.getCxUsername()).deepCopy();

        if (body.has("courseIds")) cfg.set("course_ids", body.get("courseIds"));
        for (String f : List.of("do_video", "do_document", "do_quiz", "do_homework",
                                "do_audio", "parallel", "playback_rate")) {
            if (body.has(f)) cfg.set(f, body.get(f));
        }
        // 前端「文档 / 音频」是同一个开关：提交 do_document=false 时必须同步关闭历史配置里可能残留的 do_audio，
        // 否则额度计算会把文档额度也算进来（视频板块卡会被误判为“还需要文档额度”）。
        if (body.has("do_document") && !body.has("do_audio")) {
            cfg.set("do_audio", body.get("do_document"));
        }

        // 板块级封禁：被禁的板块直接拒
        String bans = u.getBanFlags() == null ? "" : u.getBanFlags();
        for (String mod : List.of("video", "document", "quiz", "homework")) {
            if (bans.contains(mod) && cfg.path("do_" + mod).asBoolean(false)) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN,
                        "板块 " + mod + " 已被管理员封禁，请取消勾选后再试");
            }
        }
        boolean needAi = cfg.path("do_quiz").asBoolean(false) || cfg.path("do_homework").asBoolean(false);
        if (needAi && cfg.path("ai").path("api_key").asText("").isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "勾选了章节测验/作业，请先配置有效的 DeepSeek API Key");
        }

        // 校验 + 规范化全部用户可配置项（拒绝换行/控制字符/非法 courseIds/越界高级设置）
        configService.validateForUse(cfg);
        // 落库的 ini 一律抹掉 Key：库里不留明文，执行时再从当前账号配置回填
        String ini = iniBuilder.stripApiKey(iniBuilder.build(u.getCxUsername(), cfg, ""));
        int quota = u.getQuota() == null ? 1 : u.getQuota();
        TaskEntity t = service.create(u.getId(), u.getCxUsername(), ini, quota);
        configService.save(u.getCxUsername(), cfg);      // 记住这次选择
        return t;
    }

    /** 只有任务本人的会话能操作这条任务（管理员放行）；不暴露任务是否存在。 */
    private void requireOwner(Long taskId, AppUser u) {
        if (u == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED, "未登录");
        }
        boolean admin = u.getIsAdmin() != null && u.getIsAdmin() == 1;
        if (!admin && !service.isOwner(taskId, u.getId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "任务不存在");
        }
    }

    @GetMapping
    public List<TaskEntity> list(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return service.list(u.getId());
    }

    @GetMapping("/quota")
    public Map<String, Object> quota(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        int quota = u.getQuota() == null ? 1 : u.getQuota();
        return Map.of("quota", quota, "active", service.activeCount(u.getId()));
    }

    @GetMapping("/{id}/events")
    public List<TaskEvent> events(@PathVariable Long id,
                                  @RequestParam(required = false) Integer limit,
                                  @RequestParam(required = false) Long beforeSeq,
                                  HttpServletRequest req) {
        requireOwner(id, (AppUser) req.getAttribute("appUser"));
        return service.events(id, limit, beforeSeq);
    }

    @PostMapping("/{id}/captcha")
    public Map<String, Object> captcha(@PathVariable Long id, @RequestBody Map<String, String> body,
                                       HttpServletRequest req) {
        requireOwner(id, (AppUser) req.getAttribute("appUser"));
        return Map.of("ok", service.sendCaptcha(id, body.getOrDefault("value", "")));
    }

    @PostMapping("/{id}/resume")
    public Map<String, Object> resume(@PathVariable Long id, HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        requireOwner(id, u);
        int quota = u.getQuota() == null ? 1 : u.getQuota();
        return Map.of("ok", true, "taskId", service.resume(id, quota));
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable Long id, HttpServletRequest req) {
        requireOwner(id, (AppUser) req.getAttribute("appUser"));
        AppUser u = (AppUser) req.getAttribute("appUser");
        return Map.of("ok", service.deleteTaskByUser(id, u.getId()));
    }

    @DeleteMapping
    public Map<String, Object> deleteIdle(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return Map.of("ok", true, "deleted", service.deleteIdleTasksByUser(u.getId()));
    }

    @PostMapping("/{id}/stop")
    public Map<String, Object> stop(@PathVariable Long id, HttpServletRequest req) {
        requireOwner(id, (AppUser) req.getAttribute("appUser"));
        service.stop(id);
        return Map.of("ok", true);
    }
}
