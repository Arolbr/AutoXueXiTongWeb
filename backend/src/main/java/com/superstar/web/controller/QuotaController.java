package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.CourseService;
import com.superstar.web.service.QuotaService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;

/** 用户卡密兑换 / 我的额度 + 管理员卡密批次、卡密、用户额度与任务限制接口。 */
@RestController
@RequestMapping("/api")
public class QuotaController {

    private final QuotaService quota;
    private final CourseService courseService;
    private final AppUserMapper userMapper;

    public QuotaController(QuotaService quota, CourseService courseService, AppUserMapper userMapper) {
        this.quota = quota;
        this.courseService = courseService;
        this.userMapper = userMapper;
    }

    private AppUser user(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        return u;
    }

    private AppUser admin(HttpServletRequest req) {
        AppUser u = user(req);
        if (u.getIsAdmin() == null || u.getIsAdmin() != 1 || !"admin".equals(req.getAttribute("authType"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        return u;
    }

    // ------------------------------------------------------------ 普通用户 ----
    @GetMapping("/quota/me")
    public Map<String, Object> me(HttpServletRequest req) {
        return quota.me(user(req).getId());
    }

    @PostMapping("/quota/redeem")
    public Map<String, Object> redeem(@RequestBody Map<String, String> body, HttpServletRequest req) {
        return quota.redeem(user(req).getId(), body.getOrDefault("code", ""));
    }

    @DeleteMapping("/quota/redemptions/{cardId}")
    public Map<String, Object> hideRedemption(@PathVariable Long cardId, HttpServletRequest req) {
        return quota.hideUserRedemption(user(req).getId(), cardId);
    }

    @DeleteMapping("/quota/ledger/{ledgerId}")
    public Map<String, Object> hideLedger(@PathVariable Long ledgerId, HttpServletRequest req) {
        return quota.hideUserLedger(user(req).getId(), ledgerId);
    }

    // ------------------------------------------------------------ 管理员：卡密开关 ----
    @GetMapping("/admin/redeem/config")
    public Map<String, Object> switchGet(HttpServletRequest req) {
        admin(req);
        return quota.getSwitch();
    }

    @PutMapping("/admin/redeem/config")
    public Map<String, Object> switchSet(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        Object v = body.get("enabled");
        boolean enabled = v instanceof Boolean b ? b : "true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v));
        return quota.setSwitch(a.getId(), enabled);
    }

    // ------------------------------------------------------------ 管理员：批次/卡密 ----
    @GetMapping("/admin/redeem/batches")
    public List<Map<String, Object>> batches(HttpServletRequest req) {
        admin(req);
        return quota.listBatches();
    }

    @PostMapping("/admin/redeem/batches")
    public Map<String, Object> createBatch(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        if (!quota.isCardSystemEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "卡密系统当前未启用，请联系管理员");
        }
        String type = String.valueOf(body.getOrDefault("cardType", "")).trim().toUpperCase();
        if ("COURSE".equals(type)) {
            // 指定课程额度必须从“绑定用户的学习通课程列表”中选择；后端再次读取该用户课程并校验归属，
            // 不信任前端传来的课程名或任意手填课程 key。
            Object uidObj = body.get("userId");
            if (uidObj == null || String.valueOf(uidObj).trim().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "创建指定课程额度前必须先选择绑定用户");
            }
            long targetUserId;
            try {
                targetUserId = Long.parseLong(String.valueOf(uidObj).trim());
            } catch (Exception e) {
                if ("ALL".equalsIgnoreCase(String.valueOf(uidObj).trim())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定课程额度必须选择具体绑定用户，不能选择全部用户");
                }
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定用户 ID 格式不正确");
            }
            if (targetUserId <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定课程额度必须选择具体绑定用户，不能选择全部用户");
            }
            AppUser target = userMapper.selectById(targetUserId);
            if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "绑定用户不存在");
            String targetId = String.valueOf(body.getOrDefault("targetId", "")).trim();
            if (targetId.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定课程额度必须从绑定用户的课程列表中选择具体课程");
            }
            List<Map<String, String>> courses;
            try {
                courses = courseService.list(target);
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "读取绑定用户 " + target.getCxUsername() + " 的课程列表失败（请确认该用户学习通登录态有效并重新登录后再试）: " + e.getMessage());
            }
            String matchedTitle = null;
            for (Map<String, String> c : (courses == null ? new ArrayList<Map<String, String>>() : courses)) {
                if (targetId.equals(String.valueOf(c.get("key")))) {
                    matchedTitle = c.get("title");
                    break;
                }
            }
            if (matchedTitle == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "所选课程不在绑定用户 " + target.getCxUsername() + " 的课程列表中，请重新选择");
            }
            Map<String, Object> safeBody = new java.util.LinkedHashMap<>(body);
            safeBody.put("targetLabel", matchedTitle);
            body = safeBody;
        }
        return quota.createBatch(a.getId(), body);
    }

    @PostMapping("/admin/redeem/batches/{id}/void")
    public Map<String, Object> voidBatch(@PathVariable Long id, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.disableBatch(a.getId(), id);
    }

    @GetMapping("/admin/redeem/cards")
    public List<Map<String, Object>> cards(@RequestParam(required = false) Long batchId,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String code,
                                           HttpServletRequest req) {
        admin(req);
        return quota.listCards(batchId, status, code);
    }

    @PostMapping("/admin/redeem/cards/{id}/disable")
    public Map<String, Object> disableCard(@PathVariable Long id, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.disableCard(a.getId(), id);
    }

    // ------------------------------------------------------------ 管理员：用户额度 / 任务限制 ----
    @GetMapping("/admin/quota/users/{id}")
    public Map<String, Object> userQuota(@PathVariable Long id, HttpServletRequest req) {
        admin(req);
        return quota.adminUserQuota(id);
    }

    @PutMapping("/admin/quota/users/{id}/limits")
    public Map<String, Object> limits(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.setTaskLimits(a.getId(), id, body);
    }

    @PostMapping("/admin/quota/users/{id}/grant")
    public Map<String, Object> grant(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.adminGrant(a.getId(), id, body);
    }

    @PostMapping("/admin/quota/users/{id}/deduct")
    public Map<String, Object> deduct(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.adminDeduct(a.getId(), id, body);
    }

    @PostMapping("/admin/quota/users/{id}/refund")
    public Map<String, Object> refund(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        AppUser a = admin(req);
        return quota.adminRefund(a.getId(), id, body);
    }

    @GetMapping("/admin/quota/tasks/{id}/details")
    public List<Map<String, Object>> taskDetails(@PathVariable Long id, HttpServletRequest req) {
        admin(req);
        return quota.taskDetails(id);
    }

    @DeleteMapping("/admin/redeem/batches/{id}")
    public Map<String, Object> deleteBatch(@PathVariable Long id, HttpServletRequest req) {
        return quota.deleteBatch(admin(req).getId(), id);
    }

    @DeleteMapping("/admin/redeem/batches")
    public Map<String, Object> deleteAllBatches(HttpServletRequest req) {
        return quota.deleteAllBatches(admin(req).getId());
    }

    @DeleteMapping("/admin/redeem/cards/{id}")
    public Map<String, Object> deleteCard(@PathVariable Long id, HttpServletRequest req) {
        return quota.deleteCard(admin(req).getId(), id);
    }

    @DeleteMapping("/admin/redeem/cards")
    public Map<String, Object> deleteAllCards(@RequestParam(required = false) Long batchId,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) String code,
                                              HttpServletRequest req) {
        return quota.deleteAllCards(admin(req).getId(), batchId, status, code);
    }

    @DeleteMapping("/admin/quota/grants/{id}")
    public Map<String, Object> deleteGrant(@PathVariable Long id, HttpServletRequest req) {
        return quota.deleteGrant(admin(req).getId(), id);
    }

    @DeleteMapping("/admin/quota/ledger/{id}")
    public Map<String, Object> hideAdminLedger(@PathVariable Long id, HttpServletRequest req) {
        return quota.hideAdminLedger(admin(req).getId(), id);
    }

    @DeleteMapping("/admin/quota/launches/{id}")
    public Map<String, Object> deleteLaunch(@PathVariable Long id, HttpServletRequest req) {
        return quota.deleteLaunch(admin(req).getId(), id);
    }
}
