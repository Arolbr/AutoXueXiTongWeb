package com.superstar.web.service;

import com.superstar.web.entity.TaskEntity;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 卡密 + 用户额度 / 任务启动限制核心服务。
 *
 * 关键设计：
 * - app_user.quota 原有含义不变：最大同时活跃任务数（并发槽）。本服务只读写新字段。
 * - 额度消费优先级 SECTION → COURSE → GENERAL，由 QuotaPlanner 纯计算生成整案计划；
 *   方案 B：任一板块/课程不足则整个方案作废回退下一优先级，绝不跨类型混扣。
 * - 所有涉及某用户额度/卡密的操作都先 SELECT app_user.id FOR UPDATE 行锁，保证同一用户串行。
 * - 用户提交任务时预占额度与启动名额；只有 Python Core 发出匹配 taskId+executionId 的
 *   TASK_STARTED 并收到 Java start_ack ok=true 后，才把预占转为正式消费/启动记录。
 * - taskId + executionId 是幂等键；重复确认不重复扣费；未确认失败/取消自动释放预占。
 */
@Service
public class QuotaService {

    private static final Logger log = LoggerFactory.getLogger(QuotaService.class);
    private static final String SETTING_ENABLED = "redeem_system_enabled";
    private static final String CARD_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Pattern COURSE_ID = Pattern.compile("^[A-Za-z0-9_.:\\-]{1,128}$");
    private static final List<String> SECTIONS = List.of("video", "document", "quiz", "homework");
    private static final SecureRandom RNG = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final TransactionTemplate tx;
    private final int reservationHours;

    public QuotaService(JdbcTemplate jdbc, SettingsService settingsService,
                        PlatformTransactionManager txManager,
                        @org.springframework.beans.factory.annotation.Value("${superstar.quota-reservation-hours:24}") int reservationHours) {
        this.jdbc = jdbc;
        this.settingsService = settingsService;
        this.tx = new TransactionTemplate(txManager);
        this.reservationHours = Math.max(1, reservationHours);
    }

    @PostConstruct
    public void initSchema() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS redeem_card_batch ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "name VARCHAR(128) NOT NULL,"
                + "card_type VARCHAR(16) NOT NULL,"
                + "quota_amount INT NOT NULL,"
                + "target_id VARCHAR(128) DEFAULT '',"
                + "target_label VARCHAR(255) DEFAULT '',"
                + "total_count INT NOT NULL,"
                + "redeemed_count INT NOT NULL DEFAULT 0,"
                + "status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',"
                + "expires_at DATETIME NULL,"
                + "bound_user_id BIGINT NULL,"
                + "bound_account VARCHAR(64) NOT NULL DEFAULT '',"
                + "bound_all_users TINYINT NOT NULL DEFAULT 0,"
                + "issued_at DATETIME NULL,"
                + "created_by BIGINT NULL,"
                + "created_at DATETIME NOT NULL,"
                + "KEY idx_batch_created(created_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS redeem_card ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "batch_id BIGINT NOT NULL,"
                + "card_type VARCHAR(16) NOT NULL,"
                + "quota_amount INT NOT NULL,"
                + "target_id VARCHAR(128) DEFAULT '',"
                + "target_label VARCHAR(255) DEFAULT '',"
                + "code_hash CHAR(64) NOT NULL,"
                + "code_mask VARCHAR(40) NOT NULL,"
                + "status VARCHAR(16) NOT NULL DEFAULT 'UNUSED',"
                + "expires_at DATETIME NULL,"
                + "created_at DATETIME NOT NULL,"
                + "bound_user_id BIGINT NULL,"
                + "bound_account VARCHAR(64) NOT NULL DEFAULT '',"
                + "bound_all_users TINYINT NOT NULL DEFAULT 0,"
                + "issued_at DATETIME NULL,"
                + "redeemed_at DATETIME NULL,"
                + "redeemed_by BIGINT NULL,"
                + "disabled_at DATETIME NULL,"
                + "disabled_by BIGINT NULL,"
                + "UNIQUE KEY uk_card_hash(code_hash),"
                + "KEY idx_card_batch(batch_id),"
                + "KEY idx_card_redeemed(redeemed_by)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS user_quota_grant ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "user_id BIGINT NOT NULL,"
                + "quota_type VARCHAR(16) NOT NULL,"
                + "target_id VARCHAR(128) NOT NULL DEFAULT '',"
                + "target_label VARCHAR(255) NOT NULL DEFAULT '',"
                + "total_quota INT NOT NULL DEFAULT 0,"
                + "used_quota INT NOT NULL DEFAULT 0,"
                + "reserved_quota INT NOT NULL DEFAULT 0,"
                + "source_card_id BIGINT NULL,"
                + "created_at DATETIME NOT NULL,"
                + "updated_at DATETIME NOT NULL,"
                + "KEY idx_grant_user(user_id, quota_type, target_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS user_quota_ledger ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "user_id BIGINT NOT NULL,"
                + "grant_id BIGINT NULL,"
                + "task_id BIGINT NULL,"
                + "execution_id VARCHAR(64) NULL,"
                + "op_type VARCHAR(24) NOT NULL,"
                + "delta INT NOT NULL,"
                + "before_balance INT NOT NULL,"
                + "after_balance INT NOT NULL,"
                + "reason VARCHAR(255) DEFAULT '',"
                + "admin_id BIGINT NULL,"
                + "created_at DATETIME NOT NULL,"
                + "KEY idx_ledger_user(user_id, id),"
                + "KEY idx_ledger_task(task_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS task_quota_usage ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "task_id BIGINT NOT NULL,"
                + "execution_id VARCHAR(64) NOT NULL,"
                + "user_id BIGINT NOT NULL,"
                + "quota_type VARCHAR(16) NOT NULL,"
                + "status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',"
                + "total_units INT NOT NULL DEFAULT 0,"
                + "created_at DATETIME NOT NULL,"
                + "updated_at DATETIME NOT NULL,"
                + "UNIQUE KEY uk_usage_task_exec(task_id, execution_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS task_quota_detail ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "usage_id BIGINT NOT NULL,"
                + "task_id BIGINT NOT NULL,"
                + "execution_id VARCHAR(64) NOT NULL,"
                + "user_id BIGINT NOT NULL,"
                + "course_id VARCHAR(128) NOT NULL,"
                + "modules VARCHAR(255) NOT NULL DEFAULT '',"
                + "quota_type VARCHAR(16) NOT NULL,"
                + "target_id VARCHAR(128) NOT NULL DEFAULT '',"
                + "grant_id BIGINT NOT NULL,"
                + "quantity INT NOT NULL DEFAULT 1,"
                + "status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',"
                + "created_at DATETIME NOT NULL,"
                + "updated_at DATETIME NOT NULL,"
                + "KEY idx_detail_task(task_id, execution_id),"
                + "KEY idx_detail_grant(grant_id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS task_launch ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "task_id BIGINT NOT NULL,"
                + "execution_id VARCHAR(64) NOT NULL,"
                + "user_id BIGINT NOT NULL,"
                + "status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',"
                + "reserved_at DATETIME NOT NULL,"
                + "confirmed_at DATETIME NULL,"
                + "released_at DATETIME NULL,"
                + "expires_at DATETIME NOT NULL,"
                + "UNIQUE KEY uk_launch_task_exec(task_id, execution_id),"
                + "KEY idx_launch_user(user_id, status, confirmed_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.execute("CREATE TABLE IF NOT EXISTS quota_audit_log ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "admin_id BIGINT NOT NULL,"
                + "action VARCHAR(48) NOT NULL,"
                + "target_id BIGINT NULL,"
                + "detail VARCHAR(500) DEFAULT '',"
                + "before_state VARCHAR(255) DEFAULT '',"
                + "after_state VARCHAR(255) DEFAULT '',"
                + "created_at DATETIME NOT NULL,"
                + "KEY idx_audit_time(created_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        ensureColumn("app_user", "task_window_hours", "ALTER TABLE app_user ADD COLUMN task_window_hours INT NOT NULL DEFAULT 24");
        ensureColumn("app_user", "task_max_launches", "ALTER TABLE app_user ADD COLUMN task_max_launches INT NOT NULL DEFAULT 0");
        ensureColumn("app_user", "task_max_courses", "ALTER TABLE app_user ADD COLUMN task_max_courses INT NOT NULL DEFAULT 0");
        ensureColumn("task", "execution_id", "ALTER TABLE task ADD COLUMN execution_id VARCHAR(64) NULL");
        ensureColumn("task", "started_at", "ALTER TABLE task ADD COLUMN started_at DATETIME NULL");
        ensureColumn("task", "user_deleted", "ALTER TABLE task ADD COLUMN user_deleted TINYINT NOT NULL DEFAULT 0");
        ensureColumn("task", "admin_deleted", "ALTER TABLE task ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card", "user_hidden", "ALTER TABLE redeem_card ADD COLUMN user_hidden TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card_batch", "admin_deleted", "ALTER TABLE redeem_card_batch ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card", "admin_deleted", "ALTER TABLE redeem_card ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0");
        ensureColumn("user_quota_grant", "deleted", "ALTER TABLE user_quota_grant ADD COLUMN deleted TINYINT NOT NULL DEFAULT 0");
        ensureColumn("user_quota_ledger", "user_hidden", "ALTER TABLE user_quota_ledger ADD COLUMN user_hidden TINYINT NOT NULL DEFAULT 0");
        ensureColumn("user_quota_ledger", "admin_hidden", "ALTER TABLE user_quota_ledger ADD COLUMN admin_hidden TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card_batch", "bound_user_id", "ALTER TABLE redeem_card_batch ADD COLUMN bound_user_id BIGINT NULL");
        ensureColumn("redeem_card_batch", "bound_account", "ALTER TABLE redeem_card_batch ADD COLUMN bound_account VARCHAR(64) NOT NULL DEFAULT ''");
        ensureColumn("redeem_card_batch", "bound_all_users", "ALTER TABLE redeem_card_batch ADD COLUMN bound_all_users TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card_batch", "issued_at", "ALTER TABLE redeem_card_batch ADD COLUMN issued_at DATETIME NULL");
        ensureColumn("redeem_card", "bound_user_id", "ALTER TABLE redeem_card ADD COLUMN bound_user_id BIGINT NULL");
        ensureColumn("redeem_card", "bound_account", "ALTER TABLE redeem_card ADD COLUMN bound_account VARCHAR(64) NOT NULL DEFAULT ''");
        ensureColumn("redeem_card", "bound_all_users", "ALTER TABLE redeem_card ADD COLUMN bound_all_users TINYINT NOT NULL DEFAULT 0");
        ensureColumn("redeem_card", "issued_at", "ALTER TABLE redeem_card ADD COLUMN issued_at DATETIME NULL");
        try {
            jdbc.update("UPDATE redeem_card_batch SET issued_at=created_at WHERE issued_at IS NULL");
            jdbc.update("UPDATE redeem_card SET issued_at=created_at WHERE issued_at IS NULL");
        } catch (Exception e) {
            log.debug("回填发卡时间跳过: {}", e.toString());
        }
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='task' AND INDEX_NAME='uk_task_execution'", Integer.class);
            if (n == null || n == 0) {
                jdbc.execute("ALTER TABLE task ADD UNIQUE KEY uk_task_execution (execution_id)");
            }
        } catch (Exception e) {
            log.debug("task.execution_id 唯一索引检查跳过: {}", e.toString());
        }
        try {
            jdbc.update("INSERT IGNORE INTO sys_setting(`key`,`value`,`label`,`type`) VALUES(?,?,?,?)",
                    SETTING_ENABLED, "0", "卡密系统启用状态", "boolean");
        } catch (Exception e) {
            log.debug("卡密开关 seed 跳过: {}", e.toString());
        }
    }

    private void ensureColumn(String table, String column, String ddl) {
        try {
            Integer n = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? AND COLUMN_NAME=?",
                    Integer.class, table, column);
            if (n == null || n == 0) jdbc.execute(ddl);
        } catch (Exception e) {
            log.warn("补列 {}.{} 失败: {}", table, column, e.toString());
        }
    }

    // ------------------------------------------------------------ 基础工具 ----
    public boolean isCardSystemEnabled() {
        return "1".equals(settingsService.get(SETTING_ENABLED, "0").trim())
                || "true".equalsIgnoreCase(settingsService.get(SETTING_ENABLED, "0").trim());
    }

    private void requireEnabled() {
        if (!isCardSystemEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "卡密系统当前未启用，请联系管理员");
        }
    }

    private void lockUser(long userId) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM app_user WHERE id=? FOR UPDATE", Long.class, userId);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
    }

    private static LocalDateTime now() {
        return LocalDateTime.now();
    }

    private static Timestamp ts(LocalDateTime t) {
        return Timestamp.valueOf(t);
    }

    private static String fmt(Object o) {
        if (o == null) return "";
        if (o instanceof Timestamp t) return t.toLocalDateTime().toString().replace('T', ' ');
        return String.valueOf(o);
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String normalizeCode(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase().replaceAll("[^A-Z0-9]", "");
    }

    private static String formatCode(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i += 4) {
            if (sb.length() > 0) sb.append('-');
            sb.append(raw, i, Math.min(raw.length(), i + 4));
        }
        return sb.toString();
    }

    private static String maskCode(String normalized) {
        if (normalized.length() <= 8) return "****";
        return normalized.substring(0, 4) + "…" + normalized.substring(normalized.length() - 4);
    }

    private void audit(long adminId, String action, Long targetId, String detail, String before, String after) {
        try {
            jdbc.update("INSERT INTO quota_audit_log(admin_id,action,target_id,detail,before_state,after_state,created_at) VALUES(?,?,?,?,?,?,?)",
                    adminId, action, targetId, detail == null ? "" : detail, before == null ? "" : before, after == null ? "" : after, ts(now()));
        } catch (Exception e) {
            log.warn("audit 写入失败: {}", e.toString());
        }
    }

    private void ledger(long userId, long grantId, Long taskId, String executionId, String opType,
                        int delta, int beforeBal, int afterBal, String reason, Long adminId) {
        jdbc.update("INSERT INTO user_quota_ledger(user_id,grant_id,task_id,execution_id,op_type,delta,before_balance,after_balance,reason,admin_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                userId, grantId, taskId, executionId, opType, delta, beforeBal, afterBal, reason == null ? "" : reason, adminId, ts(now()));
    }

    // ------------------------------------------------------------ 卡密开关 ----
    public Map<String, Object> getSwitch() {
        return Map.of("enabled", isCardSystemEnabled());
    }

    public Map<String, Object> setSwitch(long adminId, boolean enabled) {
        return tx.execute(s -> {
            boolean before = isCardSystemEnabled();
            settingsService.put(SETTING_ENABLED, enabled ? "1" : "0");
            audit(adminId, "SWITCH", null, enabled ? "启用卡密系统" : "关闭卡密系统",
                    before ? "enabled" : "disabled", enabled ? "enabled" : "disabled");
            return Map.of("ok", true, "enabled", enabled);
        });
    }

    // ------------------------------------------------------------ 管理员卡密 ----
    public Map<String, Object> createBatch(long adminId, Map<String, Object> body) {
        requireEnabled();
        String name = String.valueOf(body.getOrDefault("name", "")).trim();
        String type = String.valueOf(body.getOrDefault("cardType", "")).trim().toUpperCase();
        int amount = asInt(body.get("quotaAmount"), 0);
        int count = asInt(body.get("count"), 0);
        String targetId = String.valueOf(body.getOrDefault("targetId", "")).trim();
        String targetLabel = String.valueOf(body.getOrDefault("targetLabel", "")).trim();
        LocalDateTime expiresAt = parseTime(body.get("expiresAt"));
        if (expiresAt != null && !expiresAt.isAfter(now())) {
            throw bad("卡密有效期截止时间不能早于或等于发卡时间，请选择晚于当前时间");
        }
        if (name.isBlank()) throw bad("请填写批次名称");
        if (name.length() > 120) throw bad("批次名称过长");
        Object uidObj = body.get("userId");
        String uidText = uidObj == null ? "" : String.valueOf(uidObj).trim();
        boolean bindAllUsers = Boolean.TRUE.equals(body.get("bindAll"))
                || "ALL".equalsIgnoreCase(uidText) || "0".equals(uidText);
        if (!bindAllUsers && uidText.isEmpty()) throw bad("创建卡密批次必须选择绑定用户或全部用户");
        if (bindAllUsers && "COURSE".equals(type)) {
            throw bad("指定课程额度必须选择具体绑定用户，不能选择全部用户");
        }
        final Long boundUserId;
        if (bindAllUsers) {
            boundUserId = null;
        } else {
            try {
                boundUserId = Long.parseLong(uidText);
                if (boundUserId <= 0) throw new NumberFormatException();
            } catch (Exception e) {
                throw bad("绑定用户 ID 格式不正确");
            }
        }
        validateGrantType(type, targetId, amount);
        if ("COURSE".equals(type) && amount != 1) {
            throw bad("指定课程额度的单张额度固定为 1 门（需要更多次请生成多张卡密）");
        }
        // 板块额度未显式传显示名时，后端统一补中文名称（视频/文档/章节测验/作业额度）
        String finalTargetLabel = ("SECTION".equals(type) && targetLabel.isBlank()) ? sectionLabel(targetId) : targetLabel;
        if (count < 1 || count > 5000) throw bad("生成数量必须在 1~5000 之间");
        return tx.execute(s -> {
            LocalDateTime n = now();
            String boundAccount;
            if (bindAllUsers) {
                boundAccount = "";
            } else {
                List<Map<String, Object>> us = jdbc.queryForList("SELECT id,cx_username FROM app_user WHERE id=?", boundUserId);
                if (us.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "绑定用户不存在");
                boundAccount = String.valueOf(us.get(0).get("cx_username"));
            }
            jdbc.update("INSERT INTO redeem_card_batch(name,card_type,quota_amount,target_id,target_label,total_count,redeemed_count,status,expires_at,bound_user_id,bound_account,bound_all_users,issued_at,created_by,created_at) VALUES(?,?,?,?,?,?,0,'ACTIVE',?,?,?,?,?,?,?)",
                    name, type, amount, targetId, finalTargetLabel, count, expiresAt == null ? null : ts(expiresAt),
                    boundUserId, boundAccount, bindAllUsers ? 1 : 0, ts(n), adminId, ts(n));
            long batchId = lastId();
            List<String> rawCodes = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String raw = null;
                for (int attempt = 0; attempt < 8; attempt++) {
                    raw = randomCode(20);
                    String hash = sha256(raw);
                    try {
                        jdbc.update("INSERT INTO redeem_card(batch_id,card_type,quota_amount,target_id,target_label,code_hash,code_mask,status,expires_at,created_at,bound_user_id,bound_account,bound_all_users,issued_at) VALUES(?,?,?,?,?,?,?,'UNUSED',?,?,?,?,?,?)",
                                batchId, type, amount, targetId, finalTargetLabel, hash, maskCode(raw), expiresAt == null ? null : ts(expiresAt), ts(n),
                                boundUserId, boundAccount, bindAllUsers ? 1 : 0, ts(n));
                        break;
                    } catch (org.springframework.dao.DuplicateKeyException dup) {
                        raw = null;
                    }
                }
                if (raw == null) throw new IllegalStateException("卡密唯一码生成冲突，请重试");
                rawCodes.add(formatCode(raw));
            }
            audit(adminId, "CREATE_BATCH", batchId, name + " " + type + " x" + count + " amount=" + amount + " target=" + targetId
                    + " bound=" + (bindAllUsers ? "ALL_USERS" : boundAccount + "(" + boundUserId + ")"), "", "ACTIVE");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("batchId", batchId);
            out.put("cards", rawCodes);
            out.put("boundUserId", boundUserId);
            out.put("boundAccount", boundAccount);
            out.put("boundAllUsers", bindAllUsers);
            out.put("issuedAt", fmt(ts(n)));
            return out;
        });
    }

    private static int asInt(Object o, int def) {
        if (o == null) return def;
        // I-02：拒绝 1.9 这类小数静默截断，也拒绝非数字字符串静默回落默认值
        if (o instanceof Float || o instanceof Double) {
            double d = ((Number) o).doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw bad("数值参数必须是整数且在允许范围内");
            }
            return (int) d;
        }
        if (o instanceof java.math.BigDecimal bd) {
            try { return bd.intValueExact(); }
            catch (ArithmeticException e) { throw bad("数值参数必须是整数且在允许范围内"); }
        }
        if (o instanceof java.math.BigInteger bi) {
            try { return bi.intValueExact(); }
            catch (ArithmeticException e) { throw bad("数值参数必须是整数且在允许范围内"); }
        }
        if (o instanceof Number n) {
            long lv = n.longValue();
            if (lv < Integer.MIN_VALUE || lv > Integer.MAX_VALUE) throw bad("数值参数超出允许范围");
            return (int) lv;
        }
        String s = String.valueOf(o).trim();
        if (!s.matches("^-?\\d{1,10}$")) throw bad("数值参数必须为整数");
        try { return Integer.parseInt(s); }
        catch (Exception e) { throw bad("数值参数超出允许范围"); }
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static LocalDateTime parseTime(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            try {
                return java.time.LocalDate.parse(s).atStartOfDay();
            } catch (Exception e2) {
                throw bad("时间格式不正确: " + s);
            }
        }
    }

    private long lastId() {
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        return id == null ? 0L : id;
    }

    private static String randomCode(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) sb.append(CARD_ALPHABET.charAt(RNG.nextInt(CARD_ALPHABET.length())));
        return sb.toString();
    }

    private static void validateGrantType(String type, String targetId, int amount) {
        if (!"GENERAL".equals(type) && !"COURSE".equals(type) && !"SECTION".equals(type)) {
            throw bad("卡密类型只能是 GENERAL / COURSE / SECTION");
        }
        if (amount < 1 || amount > 1_000_000) throw bad("单张额度必须是正整数");
        if ("GENERAL".equals(type)) {
            if (targetId != null && !targetId.isBlank()) throw bad("常规卡密不能指定课程或板块");
        } else if ("COURSE".equals(type)) {
            if (targetId == null || !COURSE_ID.matcher(targetId).matches()) throw bad("指定课程卡密必须填写合法的课程 ID");
        } else if ("SECTION".equals(type)) {
            if (!SECTIONS.contains(targetId)) throw bad("指定板块卡密只能绑定 video / document / quiz / homework");
        }
    }

    private static String sectionLabel(String targetId) {
        switch (targetId == null ? "" : targetId) {
            case "video": return "视频额度";
            case "document": return "文档额度";
            case "quiz": return "章节测验额度";
            case "homework": return "作业额度";
            default: return targetId == null ? "" : targetId;
        }
    }

    public List<Map<String, Object>> listBatches() {
        return jdbc.query("SELECT b.*, bu.cx_name bound_user_name, (SELECT COUNT(*) FROM redeem_card c WHERE c.batch_id=b.id AND c.admin_deleted=0 AND c.status='UNUSED') unused_count,"
                        + "(SELECT COUNT(*) FROM redeem_card c WHERE c.batch_id=b.id AND c.admin_deleted=0 AND c.status='DISABLED') disabled_count "
                        + "FROM redeem_card_batch b LEFT JOIN app_user bu ON bu.id=b.bound_user_id WHERE b.admin_deleted=0 ORDER BY b.id DESC LIMIT 500",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("name", rs.getString("name"));
                    m.put("cardType", rs.getString("card_type"));
                    m.put("quotaAmount", rs.getInt("quota_amount"));
                    m.put("targetId", rs.getString("target_id"));
                    m.put("targetLabel", rs.getString("target_label"));
                    m.put("totalCount", rs.getInt("total_count"));
                    m.put("redeemedCount", rs.getInt("redeemed_count"));
                    m.put("unusedCount", rs.getInt("unused_count"));
                    m.put("disabledCount", rs.getInt("disabled_count"));
                    m.put("status", rs.getString("status"));
                    m.put("expiresAt", fmt(rs.getTimestamp("expires_at")));
                    m.put("boundUserId", rs.getObject("bound_user_id"));
                    m.put("boundAccount", rs.getString("bound_account"));
                    m.put("boundUserName", rs.getString("bound_user_name"));
                    m.put("boundAllUsers", rs.getInt("bound_all_users") == 1);
                    m.put("issuedAt", fmt(rs.getTimestamp("issued_at")));
                    m.put("createdBy", rs.getObject("created_by"));
                    m.put("createdAt", fmt(rs.getTimestamp("created_at")));
                    return m;
                });
    }

    public List<Map<String, Object>> listCards(Long batchId, String status, String codeQuery) {
        StringBuilder sql = new StringBuilder("SELECT c.*, b.name batch_name, u.cx_username redeemed_account, u.cx_name redeemed_name, bu.cx_name bound_user_name "
                + "FROM redeem_card c LEFT JOIN redeem_card_batch b ON b.id=c.batch_id LEFT JOIN app_user u ON u.id=c.redeemed_by "
                + "LEFT JOIN app_user bu ON bu.id=c.bound_user_id WHERE c.admin_deleted=0");
        List<Object> args = new ArrayList<>();
        if (batchId != null && batchId > 0) { sql.append(" AND c.batch_id=?"); args.add(batchId); }
        if (status != null && !status.isBlank()) { sql.append(" AND c.status=?"); args.add(status.trim().toUpperCase()); }
        if (codeQuery != null && !codeQuery.isBlank()) {
            String norm = normalizeCode(codeQuery);
            sql.append(" AND c.code_hash=?"); args.add(sha256(norm));
        }
        sql.append(" ORDER BY c.id DESC LIMIT 500");
        return jdbc.query(sql.toString(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("batchId", rs.getLong("batch_id"));
            m.put("batchName", rs.getString("batch_name"));
            m.put("cardType", rs.getString("card_type"));
            m.put("quotaAmount", rs.getInt("quota_amount"));
            m.put("targetId", rs.getString("target_id"));
            m.put("targetLabel", rs.getString("target_label"));
            m.put("codeMask", rs.getString("code_mask"));
            m.put("status", rs.getString("status"));
            m.put("expiresAt", fmt(rs.getTimestamp("expires_at")));
            m.put("createdAt", fmt(rs.getTimestamp("created_at")));
            m.put("boundUserId", rs.getObject("bound_user_id"));
            m.put("boundAccount", rs.getString("bound_account"));
            m.put("boundUserName", rs.getString("bound_user_name"));
            m.put("boundAllUsers", rs.getInt("bound_all_users") == 1);
            m.put("issuedAt", fmt(rs.getTimestamp("issued_at")));
            m.put("redeemedAt", fmt(rs.getTimestamp("redeemed_at")));
            m.put("redeemedBy", rs.getObject("redeemed_by"));
            m.put("redeemedAccount", rs.getString("redeemed_account"));
            m.put("redeemedName", rs.getString("redeemed_name"));
            return m;
        }, args.toArray());
    }

    public Map<String, Object> disableCard(long adminId, long cardId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,status,batch_id FROM redeem_card WHERE id=? FOR UPDATE", cardId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "卡密不存在");
            String st = String.valueOf(rows.get(0).get("status"));
            if ("REDEEMED".equals(st)) throw bad("已兑换的卡密不能禁用，请通过额度调整/退款处理");
            if ("UNUSED".equals(st)) {
                jdbc.update("UPDATE redeem_card SET status='DISABLED',disabled_at=?,disabled_by=? WHERE id=? AND status='UNUSED'", ts(now()), adminId, cardId);
                audit(adminId, "DISABLE_CARD", cardId, "禁用未兑换卡密", st, "DISABLED");
            }
            return Map.of("ok", true);
        });
    }

    public Map<String, Object> disableBatch(long adminId, long batchId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,status FROM redeem_card_batch WHERE id=? FOR UPDATE", batchId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "批次不存在");
            int n = jdbc.update("UPDATE redeem_card SET status='DISABLED',disabled_at=?,disabled_by=? WHERE batch_id=? AND status='UNUSED'", ts(now()), adminId, batchId);
            jdbc.update("UPDATE redeem_card_batch SET status='VOIDED' WHERE id=?", batchId);
            audit(adminId, "VOID_BATCH", batchId, "作废未兑换卡密 " + n + " 张", String.valueOf(rows.get(0).get("status")), "VOIDED");
            return Map.of("ok", true, "disabledCount", n);
        });
    }

    // ------------------------------------------------------------ 用户兑换 ----
    public Map<String, Object> redeem(long userId, String rawCode) {
        requireEnabled();
        String norm = normalizeCode(rawCode);
        if (norm.length() < 16 || norm.length() > 64) throw bad("卡密格式不正确");
        String hash = sha256(norm);
        return tx.execute(s -> {
            lockUser(userId);
            String currentAccount = jdbc.queryForObject("SELECT cx_username FROM app_user WHERE id=?", String.class, userId);
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM redeem_card WHERE code_hash=? FOR UPDATE", hash);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "卡密不存在");
            Map<String, Object> c = rows.get(0);
            long cardId = ((Number) c.get("id")).longValue();
            Object boundUidObj = c.get("bound_user_id");
            String boundAccount = c.get("bound_account") == null ? "" : String.valueOf(c.get("bound_account"));
            boolean boundAllUsers = c.get("bound_all_users") != null && ((Number) c.get("bound_all_users")).intValue() == 1;
            if (!boundAllUsers) {
                if (boundUidObj == null || boundAccount.isBlank()) {
                    // 旧版本生成的未绑定卡密不允许再兑换，避免被他人捡漏盗用；需管理员按用户重新签发
                    throw bad("该卡密未绑定用户，已失效，请联系管理员重新签发");
                }
                long boundUid = ((Number) boundUidObj).longValue();
                if (boundUid != userId || !boundAccount.equals(currentAccount)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该卡密已绑定其他用户，无法兑换");
                }
            }
            String status = String.valueOf(c.get("status"));
            if ("REDEEMED".equals(status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "该卡密已被兑换");
            if ("DISABLED".equals(status)) throw bad("该卡密已被禁用或作废");
            if (c.get("expires_at") != null) {
                LocalDateTime exp = ((Timestamp) c.get("expires_at")).toLocalDateTime();
                if (now().isAfter(exp)) throw bad("该卡密已过期");
            }
            long batchId = ((Number) c.get("batch_id")).longValue();
            List<Map<String, Object>> br = jdbc.queryForList("SELECT status FROM redeem_card_batch WHERE id=? FOR UPDATE", batchId);
            if (br.isEmpty() || !"ACTIVE".equals(String.valueOf(br.get(0).get("status")))) throw bad("该卡密所属批次已作废");
            String type = String.valueOf(c.get("card_type"));
            int amount = ((Number) c.get("quota_amount")).intValue();
            String targetId = c.get("target_id") == null ? "" : String.valueOf(c.get("target_id"));
            String targetLabel = c.get("target_label") == null ? "" : String.valueOf(c.get("target_label"));
            int updated = jdbc.update("UPDATE redeem_card SET status='REDEEMED',redeemed_by=?,redeemed_at=? WHERE id=? AND status='UNUSED'", userId, ts(now()), cardId);
            if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "该卡密已被兑换");
            jdbc.update("UPDATE redeem_card_batch SET redeemed_count=redeemed_count+1 WHERE id=?", batchId);
            LocalDateTime n = now();
            jdbc.update("INSERT INTO user_quota_grant(user_id,quota_type,target_id,target_label,total_quota,used_quota,reserved_quota,source_card_id,created_at,updated_at) VALUES(?,?,?,?,?,0,0,?,?,?)",
                    userId, type, targetId, targetLabel, amount, cardId, ts(n), ts(n));
            long grantId = lastId();
            ledger(userId, grantId, null, null, "GRANT", amount, 0, amount, "兑换卡密 " + String.valueOf(c.get("code_mask")), null);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("grantId", grantId);
            out.put("quotaType", type);
            out.put("quotaAmount", amount);
            out.put("targetId", targetId);
            out.put("targetLabel", targetLabel);
            return out;
        });
    }

    // ------------------------------------------------------------ 用户查询 ----
    public Map<String, Object> me(long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", isCardSystemEnabled());
        out.put("grants", grantsOf(userId));
        int[] lim = limitsOf(userId);
        out.put("limits", Map.of("windowHours", lim[0], "maxLaunches", lim[1], "maxCourses", lim[2]));
        out.put("launches", launchStats(userId, lim[0], lim[1]));
        // 卡密系统开关是额度校验的总开关：关闭时所有用户都暂停校验/扣除课程额度（已有额度保留），重新开启后恢复
        out.put("quotaEnforced", isCardSystemEnabled());
        out.put("redemptions", jdbc.query("SELECT c.id,c.card_type,c.quota_amount,c.target_id,c.target_label,c.code_mask,c.redeemed_at,c.issued_at "
                        + "FROM redeem_card c WHERE c.redeemed_by=? AND c.user_hidden=0 ORDER BY c.redeemed_at DESC LIMIT 50",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("cardId", rs.getLong("id"));
                    m.put("cardType", rs.getString("card_type"));
                    m.put("quotaAmount", rs.getInt("quota_amount"));
                    m.put("cardQuota", rs.getInt("quota_amount"));
                    m.put("targetId", rs.getString("target_id"));
                    m.put("targetLabel", rs.getString("target_label"));
                    m.put("codeMask", rs.getString("code_mask"));
                    m.put("redeemedAt", fmt(rs.getTimestamp("redeemed_at")));
                    m.put("redeemTime", fmt(rs.getTimestamp("redeemed_at")));
                    m.put("issuedAt", fmt(rs.getTimestamp("issued_at")));
                    return m;
                }, userId));
        out.put("ledger", ledgerOf(userId, 100, false));
        return out;
    }

    private List<Map<String, Object>> grantsOf(long userId) {
        return jdbc.query("SELECT * FROM user_quota_grant WHERE user_id=? AND deleted=0 ORDER BY id", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            int total = rs.getInt("total_quota"), used = rs.getInt("used_quota"), res = rs.getInt("reserved_quota");
            m.put("id", rs.getLong("id"));
            m.put("quotaType", rs.getString("quota_type"));
            m.put("targetId", rs.getString("target_id"));
            m.put("targetLabel", rs.getString("target_label"));
            m.put("totalQuota", total);
            m.put("usedQuota", used);
            m.put("reservedQuota", res);
            m.put("availableQuota", Math.max(0, total - used - res));
            m.put("sourceCardId", rs.getObject("source_card_id"));
            m.put("createdAt", fmt(rs.getTimestamp("created_at")));
            m.put("updatedAt", fmt(rs.getTimestamp("updated_at")));
            return m;
        }, userId);
    }

    private List<Map<String, Object>> ledgerOf(long userId, int limit, boolean adminView) {
        String sql = "SELECT l.*, g.quota_type, g.target_id FROM user_quota_ledger l LEFT JOIN user_quota_grant g ON g.id=l.grant_id WHERE l.user_id=? "
                + (adminView ? "AND l.admin_hidden=0 " : "AND l.user_hidden=0 ")
                + "ORDER BY l.id DESC LIMIT ?";
        return jdbc.query(sql,
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("grantId", rs.getObject("grant_id"));
                    m.put("quotaType", rs.getString("quota_type"));
                    m.put("targetId", rs.getString("target_id"));
                    m.put("taskId", rs.getObject("task_id"));
                    m.put("executionId", rs.getString("execution_id"));
                    m.put("opType", rs.getString("op_type"));
                    m.put("delta", rs.getInt("delta"));
                    m.put("beforeBalance", rs.getInt("before_balance"));
                    m.put("afterBalance", rs.getInt("after_balance"));
                    m.put("reason", rs.getString("reason"));
                    m.put("adminId", rs.getObject("admin_id"));
                    m.put("createdAt", fmt(rs.getTimestamp("created_at")));
                    return m;
                }, userId, limit);
    }

    private int[] limitsOf(long userId) {
        List<int[]> list = jdbc.query("SELECT COALESCE(task_window_hours,24), COALESCE(task_max_launches,0), COALESCE(task_max_courses,0) FROM app_user WHERE id=?",
                (rs, i) -> new int[]{rs.getInt(1), rs.getInt(2), rs.getInt(3)}, userId);
        return list.isEmpty() ? new int[]{24, 0, 0} : list.get(0);
    }

    private Map<String, Object> launchStats(long userId, int windowHours, int maxLaunches) {
        int win = windowHours > 0 ? windowHours : 24;
        LocalDateTime cutoff = now().minusHours(win);
        LocalDateTime n = now();
        int confirmed = jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=? AND status='CONFIRMED' AND confirmed_at>=?",
                Integer.class, userId, ts(cutoff));
        int reserved = jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=? AND status='RESERVED' AND expires_at>=?",
                Integer.class, userId, ts(n));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("windowHours", win);
        m.put("maxLaunches", maxLaunches);
        m.put("confirmedCount", confirmed);
        m.put("reservedCount", reserved);
        m.put("recentCount", confirmed + reserved);
        m.put("remaining", maxLaunches > 0 ? Math.max(0, maxLaunches - confirmed - reserved) : -1);
        return m;
    }

    // ------------------------------------------------------------ 管理员用户额度/限制 ----
    public Map<String, Object> adminUserQuota(long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        int[] lim = limitsOf(userId);
        out.put("limits", Map.of("windowHours", lim[0], "maxLaunches", lim[1], "maxCourses", lim[2]));
        out.put("grants", grantsOf(userId));
        out.put("launches", launchStats(userId, lim[0], lim[1]));
        out.put("ledger", ledgerOf(userId, 200, true));
        out.put("recentLaunches", jdbc.query("SELECT id,task_id,execution_id,status,reserved_at,confirmed_at,released_at FROM task_launch WHERE user_id=? ORDER BY id DESC LIMIT 50",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("taskId", rs.getLong("task_id"));
                    m.put("executionId", rs.getString("execution_id"));
                    m.put("status", rs.getString("status"));
                    m.put("reservedAt", fmt(rs.getTimestamp("reserved_at")));
                    m.put("confirmedAt", fmt(rs.getTimestamp("confirmed_at")));
                    m.put("releasedAt", fmt(rs.getTimestamp("released_at")));
                    return m;
                }, userId));
        out.put("refundTasks", jdbc.query("SELECT DISTINCT task_id,grant_id FROM task_quota_detail WHERE user_id=? AND task_id IS NOT NULL AND grant_id IS NOT NULL ORDER BY task_id DESC LIMIT 200",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("taskId", rs.getLong("task_id"));
                    m.put("grantId", rs.getLong("grant_id"));
                    return m;
                }, userId));
        return out;
    }

    public Map<String, Object> setTaskLimits(long adminId, long userId, Map<String, Object> body) {
        int window = asInt(body.get("windowHours"), 24);
        int maxLaunches = asInt(body.get("maxLaunches"), 0);
        int maxCourses = asInt(body.get("maxCourses"), 0);
        if (window < 1 || window > 24 * 366) throw bad("时间窗口小时数必须在 1~8784 之间");
        if (maxLaunches < 0 || maxLaunches > 1_000_000) throw bad("最大启动次数不能为负数");
        if (maxCourses < 0 || maxCourses > 10_000) throw bad("最大课程数不能为负数");
        return tx.execute(s -> {
            lockUser(userId);
            int[] before = limitsOf(userId);
            jdbc.update("UPDATE app_user SET task_window_hours=?,task_max_launches=?,task_max_courses=? WHERE id=?",
                    window, maxLaunches, maxCourses, userId);
            audit(adminId, "SET_TASK_LIMITS", userId, "window=" + window + " launches=" + maxLaunches + " courses=" + maxCourses,
                    before[0] + "/" + before[1] + "/" + before[2], window + "/" + maxLaunches + "/" + maxCourses);
            return Map.of("ok", true, "windowHours", window, "maxLaunches", maxLaunches, "maxCourses", maxCourses);
        });
    }

    public Map<String, Object> adminGrant(long adminId, long userId, Map<String, Object> body) {
        String type = String.valueOf(body.getOrDefault("quotaType", "")).trim().toUpperCase();
        String targetId = String.valueOf(body.getOrDefault("targetId", "")).trim();
        String targetLabel = String.valueOf(body.getOrDefault("targetLabel", "")).trim();
        int amount = asInt(body.get("amount"), 0);
        String reason = String.valueOf(body.getOrDefault("reason", "")).trim();
        validateGrantType(type, targetId, amount);
        if (reason.isBlank()) throw bad("请填写调整原因");
        return tx.execute(s -> {
            lockUser(userId);
            LocalDateTime n = now();
            jdbc.update("INSERT INTO user_quota_grant(user_id,quota_type,target_id,target_label,total_quota,used_quota,reserved_quota,source_card_id,created_at,updated_at) VALUES(?,?,?,?,?,0,0,NULL,?,?)",
                    userId, type, "GENERAL".equals(type) ? "" : targetId, targetLabel, amount, ts(n), ts(n));
            long gid = lastId();
            ledger(userId, gid, null, null, "ADMIN_GRANT", amount, 0, amount, reason, adminId);
            audit(adminId, "ADMIN_GRANT", userId, type + " " + targetId + " +" + amount + " " + reason, "", "+" + amount);
            return Map.of("ok", true, "grantId", gid, "amount", amount);
        });
    }

    public Map<String, Object> adminDeduct(long adminId, long userId, Map<String, Object> body) {
        Long grantId = body.get("grantId") == null ? null : Long.valueOf(String.valueOf(body.get("grantId")));
        int amount = asInt(body.get("amount"), 0);
        String reason = String.valueOf(body.getOrDefault("reason", "")).trim();
        if (amount < 1) throw bad("扣除数量必须是正整数");
        if (reason.isBlank()) throw bad("请填写调整原因");
        return tx.execute(s -> {
            lockUser(userId);
            List<Map<String, Object>> grants;
            if (grantId != null) {
                grants = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE id=? AND user_id=? AND deleted=0 FOR UPDATE", grantId, userId);
                if (grants.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "额度授权记录不存在");
            } else {
                String type = String.valueOf(body.getOrDefault("quotaType", "")).trim().toUpperCase();
                String targetId = String.valueOf(body.getOrDefault("targetId", "")).trim();
                if (!"GENERAL".equals(type) && !"COURSE".equals(type) && !"SECTION".equals(type)) throw bad("请指定扣减的额度授权或类型");
                grants = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE user_id=? AND quota_type=? AND target_id=? AND deleted=0 ORDER BY id FOR UPDATE", userId, type, targetId);
            }
            int left = amount;
            for (Map<String, Object> g : grants) {
                if (left <= 0) break;
                long id = ((Number) g.get("id")).longValue();
                int total = ((Number) g.get("total_quota")).intValue(), used = ((Number) g.get("used_quota")).intValue(), res = ((Number) g.get("reserved_quota")).intValue();
                int avail = Math.max(0, total - used - res);
                int take = Math.min(left, avail);
                if (take <= 0) continue;
                jdbc.update("UPDATE user_quota_grant SET total_quota=total_quota-?,updated_at=? WHERE id=?", take, ts(now()), id);
                ledger(userId, id, null, null, "ADMIN_DEDUCT", -take, avail, avail - take, reason, adminId);
                left -= take;
            }
            if (left > 0) throw bad("可扣减额度不足，尚差 " + left + " 门");
            audit(adminId, "ADMIN_DEDUCT", userId, "扣减 " + amount + " " + reason, "", "-" + amount);
            return Map.of("ok", true, "deducted", amount);
        });
    }

    public Map<String, Object> adminRefund(long adminId, long userId, Map<String, Object> body) {
        Long grantId = body.get("grantId") == null ? null : Long.valueOf(String.valueOf(body.get("grantId")));
        Long taskId = body.get("taskId") == null ? null : Long.valueOf(String.valueOf(body.get("taskId")));
        int amount = asInt(body.get("amount"), 0);
        String reason = String.valueOf(body.getOrDefault("reason", "")).trim();
        if (grantId == null) throw bad("退款必须指定额度授权记录 grantId");
        if (amount < 1) throw bad("退款数量必须是正整数");
        if (reason.isBlank()) throw bad("请填写退款原因");
        return tx.execute(s -> {
            lockUser(userId);
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE id=? AND user_id=? AND deleted=0 FOR UPDATE", grantId, userId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "额度授权记录不存在");
            Map<String, Object> g = rows.get(0);
            int total = ((Number) g.get("total_quota")).intValue(), used = ((Number) g.get("used_quota")).intValue(), res = ((Number) g.get("reserved_quota")).intValue();
            if (used < amount) throw bad("已消耗额度不足，无法退款 " + amount + " 门");
            int availBefore = Math.max(0, total - used - res);
            jdbc.update("UPDATE user_quota_grant SET used_quota=used_quota-?,updated_at=? WHERE id=?", amount, ts(now()), grantId);
            ledger(userId, grantId, taskId, null, "REFUND", amount, availBefore, availBefore + amount, reason, adminId);
            if (taskId != null) {
                jdbc.update("UPDATE task_quota_detail SET status='REFUNDED',updated_at=? WHERE task_id=? AND grant_id=? AND status='CONSUMED' LIMIT " + amount,
                        ts(now()), taskId, grantId);
            }
            audit(adminId, "REFUND", userId, "grant=" + grantId + " task=" + taskId + " +" + amount + " " + reason, "", "+" + amount);
            return Map.of("ok", true, "refunded", amount);
        });
    }

    // ------------------------------------------------------------ 任务额度预占 ----
    public void reserveForNewTask(TaskEntity task) {
        long userId = task.getUserId();
        String executionId = task.getExecutionId();
        if (executionId == null || executionId.isBlank()) throw new IllegalStateException("任务缺少 executionId");
        Selection sel = parseConfig(task.getConfigText());
        if (sel.courses.isEmpty()) throw bad("请至少选择一门课程");
        if (sel.modules.isEmpty()) throw bad("请至少选择一个任务板块");
        tx.executeWithoutResult(status -> {
            lockUser(userId);
            int[] lim = limitsOf(userId);
            int window = lim[0] > 0 ? lim[0] : 24;
            int maxLaunches = lim[1], maxCourses = lim[2];
            if (maxCourses > 0 && sel.courses.size() > maxCourses) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "单次任务最多选择 " + maxCourses + " 门课程，本次选择了 " + sel.courses.size() + " 门");
            }
            LocalDateTime n = now();
            releaseExpiredForUser(userId, n);
            LocalDateTime cutoff = n.minusHours(window);
            int confirmed = jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=? AND status='CONFIRMED' AND confirmed_at>=?",
                    Integer.class, userId, ts(cutoff));
            int reserved = jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=? AND status='RESERVED' AND expires_at>=?",
                    Integer.class, userId, ts(n));
            if (maxLaunches > 0 && confirmed + reserved >= maxLaunches) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "最近 " + window + " 小时内任务启动次数已达上限（" + (confirmed + reserved) + "/" + maxLaunches + "）");
            }
            // 只由管理员卡密系统开关决定是否校验/预占课程额度；关闭时老用户与已有额度用户都不再校验，已发放额度保留不动
            boolean enforce = isCardSystemEnabled();
            if (enforce) {
                List<Map<String, Object>> grows = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE user_id=? AND deleted=0 ORDER BY id FOR UPDATE", userId);
                List<QuotaPlanner.Grant> grants = new ArrayList<>();
                for (Map<String, Object> g : grows) {
                    grants.add(new QuotaPlanner.Grant(
                            ((Number) g.get("id")).longValue(), String.valueOf(g.get("quota_type")),
                            g.get("target_id") == null ? "" : String.valueOf(g.get("target_id")),
                            ((Number) g.get("total_quota")).intValue(), ((Number) g.get("used_quota")).intValue(),
                            ((Number) g.get("reserved_quota")).intValue()));
                }
                QuotaPlanner.Plan plan;
                try {
                    plan = QuotaPlanner.plan(sel.courses, sel.modules, grants);
                } catch (QuotaPlanner.InsufficientQuotaException e) {
                    throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED, e.getMessage());
                }
                jdbc.update("INSERT INTO task_quota_usage(task_id,execution_id,user_id,quota_type,status,total_units,created_at,updated_at) VALUES(?,?,?,?,'RESERVED',?,?,?)",
                        task.getId(), executionId, userId, plan.quotaType, plan.allocations.size(), ts(n), ts(n));
                long usageId = lastId();
                Map<Long, QuotaPlanner.Grant> gmap = new LinkedHashMap<>();
                for (QuotaPlanner.Grant g : grants) gmap.put(g.id, g);
                for (QuotaPlanner.Allocation a : plan.allocations) {
                    QuotaPlanner.Grant g = gmap.get(a.grantId);
                    int beforeAvail = g.available();
                    int updated = jdbc.update("UPDATE user_quota_grant SET reserved_quota=reserved_quota+1,updated_at=? WHERE id=? AND used_quota+reserved_quota+1<=total_quota", ts(n), a.grantId);
                    if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "额度预占冲突，请重试");
                    // 更新内存中的 grant reserved，供同一任务后续分配正确计算余额
                    QuotaPlanner.Grant mutated = new QuotaPlanner.Grant(g.id, g.quotaType, g.targetId, g.total, g.used, g.reserved + 1);
                    gmap.put(g.id, mutated);
                    jdbc.update("INSERT INTO task_quota_detail(usage_id,task_id,execution_id,user_id,course_id,modules,quota_type,target_id,grant_id,quantity,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,1,'RESERVED',?,?)",
                            usageId, task.getId(), executionId, userId, a.courseId, a.modules, a.quotaType, a.targetId, a.grantId, ts(n), ts(n));
                    ledger(userId, a.grantId, task.getId(), executionId, "RESERVE", -1, beforeAvail, beforeAvail - 1, "任务预占额度", null);
                }
            }
            LocalDateTime expires = n.plusHours(reservationHours);
            jdbc.update("INSERT INTO task_launch(task_id,execution_id,user_id,status,reserved_at,expires_at) VALUES(?,?,?,'RESERVED',?,?)",
                    task.getId(), executionId, userId, ts(n), ts(expires));
        });
    }

    private static final class Selection {
        final List<String> courses = new ArrayList<>();
        final List<String> modules = new ArrayList<>();
    }

    private Selection parseConfig(String ini) {
        Selection sel = new Selection();
        Set<String> courses = new LinkedHashSet<>();
        Set<String> mods = new LinkedHashSet<>();
        String section = "";
        boolean doVideo = false, doDoc = false, doAudio = false, doQuiz = false, doHw = false;
        for (String raw : (ini == null ? "" : ini).split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
            if (line.startsWith("[") && line.endsWith("]")) { section = line.substring(1, line.length() - 1).trim().toLowerCase(); continue; }
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim().toLowerCase();
            String v = line.substring(eq + 1).trim();
            if ("course".equals(section) && "course_ids".equals(k)) {
                for (String c : v.split(",")) { String cc = c.trim(); if (!cc.isEmpty()) courses.add(cc); }
            } else if ("task".equals(section)) {
                if ("do_video".equals(k)) doVideo = "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
                else if ("do_document".equals(k)) doDoc = "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
                else if ("do_audio".equals(k)) doAudio = "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
                else if ("do_quiz".equals(k)) doQuiz = "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
                else if ("do_homework".equals(k)) doHw = "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
            }
        }
        for (String c : courses) {
            if (!COURSE_ID.matcher(c).matches()) throw bad("课程 ID 格式不合法: " + c);
            sel.courses.add(c);
        }
        if (doVideo) mods.add("video");
        if (doDoc || doAudio) mods.add("document");
        if (doQuiz) mods.add("quiz");
        if (doHw) mods.add("homework");
        sel.modules.addAll(mods);
        return sel;
    }

    // ------------------------------------------------------------ 启动确认 / 释放 ----
    private void releaseExpiredForUser(long userId, LocalDateTime n) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT task_id,execution_id FROM task_launch WHERE user_id=? AND status='RESERVED' AND expires_at<?", userId, ts(n));
        for (Map<String, Object> r : rows) {
            long taskId = ((Number) r.get("task_id")).longValue();
            String eid = String.valueOf(r.get("execution_id"));
            releaseInternal(taskId, eid, "额度预占超时自动释放", n);
            jdbc.update("UPDATE task SET status='STOPPED',finished_at=?,error_msg=? WHERE id=? AND status IN ('PENDING','RUNNING')",
                    ts(n), "额度预占已过期，请重新创建任务", taskId);
        }
    }

    /** 把某个 RESERVED 的 task_launch + 额度明细整案释放（幂等；已确认的不释放）。 */
    private void releaseInternal(long taskId, String executionId, String reason, LocalDateTime n) {
        List<Map<String, Object>> launches = jdbc.queryForList(
                "SELECT * FROM task_launch WHERE task_id=? AND execution_id=? FOR UPDATE", taskId, executionId);
        if (launches.isEmpty()) return;
        Map<String, Object> l = launches.get(0);
        if (!"RESERVED".equals(String.valueOf(l.get("status")))) return;
        long userId = ((Number) l.get("user_id")).longValue();
        lockUser(userId);
        jdbc.update("UPDATE task_launch SET status='RELEASED',released_at=? WHERE id=? AND status='RESERVED'", ts(n), ((Number) l.get("id")).longValue());
        List<Map<String, Object>> details = jdbc.queryForList(
                "SELECT * FROM task_quota_detail WHERE task_id=? AND execution_id=? AND status='RESERVED' ORDER BY grant_id,id FOR UPDATE", taskId, executionId);
        for (Map<String, Object> d : details) {
            long gid = ((Number) d.get("grant_id")).longValue();
            int qty = ((Number) d.get("quantity")).intValue();
            List<Map<String, Object>> gs = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE id=? FOR UPDATE", gid);
            if (gs.isEmpty()) continue;
            Map<String, Object> g = gs.get(0);
            int total = ((Number) g.get("total_quota")).intValue(), used = ((Number) g.get("used_quota")).intValue(), res = ((Number) g.get("reserved_quota")).intValue();
            int before = Math.max(0, total - used - res);
            int dec = Math.min(qty, res);
            if (dec > 0) jdbc.update("UPDATE user_quota_grant SET reserved_quota=reserved_quota-?,updated_at=? WHERE id=?", dec, ts(n), gid);
            ledger(userId, gid, taskId, executionId, "RELEASE", dec, before, before + dec, reason, null);
            jdbc.update("UPDATE task_quota_detail SET status='RELEASED',updated_at=? WHERE id=?", ts(n), ((Number) d.get("id")).longValue());
        }
        jdbc.update("UPDATE task_quota_usage SET status='RELEASED',updated_at=? WHERE task_id=? AND execution_id=? AND status='RESERVED'", ts(n), taskId, executionId);
    }

    public void releaseUnconfirmed(long taskId, String executionId, String reason) {
        if (executionId == null || executionId.isBlank()) return;
        try {
            tx.executeWithoutResult(s -> releaseInternal(taskId, executionId, reason == null ? "任务未确认启动，释放预占" : reason, now()));
        } catch (Exception e) {
            log.warn("任务 {} 释放预占失败: {}", taskId, e.toString());
        }
    }

    public void releaseUnconfirmedForTask(long taskId, String reason) {
        try {
            List<String> eids = jdbc.queryForList(
                    "SELECT execution_id FROM task WHERE id=? UNION ALL SELECT execution_id FROM task_launch WHERE task_id=? AND status='RESERVED'",
                    String.class, taskId, taskId);
            Set<String> uniq = new LinkedHashSet<>();
            for (String e : eids) if (e != null && !e.isBlank()) uniq.add(e);
            for (String e : uniq) releaseUnconfirmed(taskId, e, reason);
        } catch (Exception e) {
            log.warn("任务 {} 释放预占失败: {}", taskId, e.toString());
        }
    }

    public boolean confirmTaskStarted(long taskId, String executionId) {
        try {
            Boolean ok = tx.execute(s -> {
                List<Map<String, Object>> tsRows = jdbc.queryForList("SELECT id,user_id,status,execution_id FROM task WHERE id=? FOR UPDATE", taskId);
                if (tsRows.isEmpty()) return false;
                Map<String, Object> tr = tsRows.get(0);
                long userId = ((Number) tr.get("user_id")).longValue();
                String taskEid = tr.get("execution_id") == null ? "" : String.valueOf(tr.get("execution_id"));
                if (executionId == null || executionId.isBlank()) return false;
                if (!taskEid.isBlank() && !executionId.equals(taskEid)) return false;
                if ("STOPPED".equals(String.valueOf(tr.get("status")))) return false;
                lockUser(userId);
                LocalDateTime n = now();
                List<Map<String, Object>> launches = jdbc.queryForList(
                        "SELECT * FROM task_launch WHERE task_id=? AND execution_id=? FOR UPDATE", taskId, executionId);
                if (launches.isEmpty()) {
                    // 升级前已存在的旧任务没有预占记录：兼容放行并补一条已确认启动记录
                    jdbc.update("INSERT INTO task_launch(task_id,execution_id,user_id,status,reserved_at,confirmed_at,expires_at) VALUES(?,?,?,'CONFIRMED',?,?,?)",
                            taskId, executionId, userId, ts(n), ts(n), ts(n));
                    jdbc.update("UPDATE task SET started_at=? WHERE id=? AND started_at IS NULL", ts(n), taskId);
                    return true;
                }
                Map<String, Object> l = launches.get(0);
                String lst = String.valueOf(l.get("status"));
                if ("CONFIRMED".equals(lst)) return true;    // 幂等：重复 TASK_STARTED 不重复扣费
                if ("RELEASED".equals(lst)) return false;
                Object exp = l.get("expires_at");
                if (exp instanceof Timestamp et && n.isAfter(et.toLocalDateTime())) return false;
                List<Map<String, Object>> details = jdbc.queryForList(
                        "SELECT * FROM task_quota_detail WHERE task_id=? AND execution_id=? AND status='RESERVED' ORDER BY grant_id,id FOR UPDATE", taskId, executionId);
                for (Map<String, Object> d : details) {
                    long gid = ((Number) d.get("grant_id")).longValue();
                    int qty = ((Number) d.get("quantity")).intValue();
                    List<Map<String, Object>> gs = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE id=? FOR UPDATE", gid);
                    if (gs.isEmpty()) throw new IllegalStateException("额度授权记录不存在");
                    Map<String, Object> g = gs.get(0);
                    int total = ((Number) g.get("total_quota")).intValue(), used = ((Number) g.get("used_quota")).intValue(), res = ((Number) g.get("reserved_quota")).intValue();
                    if (res < qty) throw new IllegalStateException("预占额度异常，无法确认扣除");
                    int avail = Math.max(0, total - used - res);
                    jdbc.update("UPDATE user_quota_grant SET used_quota=used_quota+?,reserved_quota=reserved_quota-?,updated_at=? WHERE id=?", qty, qty, ts(n), gid);
                    ledger(userId, gid, taskId, executionId, "CONSUME", 0, avail, avail, "任务已确认启动，预占转为正式消耗", null);
                    jdbc.update("UPDATE task_quota_detail SET status='CONSUMED',updated_at=? WHERE id=?", ts(n), ((Number) d.get("id")).longValue());
                }
                jdbc.update("UPDATE task_quota_usage SET status='CONSUMED',updated_at=? WHERE task_id=? AND execution_id=? AND status='RESERVED'", ts(n), taskId, executionId);
                jdbc.update("UPDATE task_launch SET status='CONFIRMED',confirmed_at=? WHERE id=?", ts(n), ((Number) l.get("id")).longValue());
                jdbc.update("UPDATE task SET started_at=COALESCE(started_at,?) WHERE id=?", ts(n), taskId);
                return true;
            });
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            log.warn("任务 {} 确认启动失败: {}", taskId, e.toString());
            return false;
        }
    }

    /** 扫描并回收过期/孤儿预占（服务重启、Java/Python 崩溃、任务删除/取消后兜底）。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
    public void reconcileReservations() {
        try {
            LocalDateTime n = now();
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT l.task_id,l.execution_id FROM task_launch l WHERE l.status='RESERVED' AND "
                    + "(l.expires_at < ? OR NOT EXISTS (SELECT 1 FROM task t WHERE t.id=l.task_id AND t.status IN ('PENDING','RUNNING'))) LIMIT 500", ts(n));
            for (Map<String, Object> r : rows) {
                long taskId = ((Number) r.get("task_id")).longValue();
                String eid = String.valueOf(r.get("execution_id"));
                tx.executeWithoutResult(s -> {
                    releaseInternal(taskId, eid, "异常预占回收", now());
                    jdbc.update("UPDATE task SET status='STOPPED',finished_at=?,error_msg=? WHERE id=? AND status IN ('PENDING','RUNNING') AND NOT EXISTS (SELECT 1 FROM task_launch l WHERE l.task_id=task.id AND l.status IN ('CONFIRMED'))",
                            ts(now()), "额度预占已过期或失效，请重新创建任务", taskId);
                });
            }
        } catch (Exception e) {
            log.debug("预占对账失败: {}", e.toString());
        }
    }

    // ------------------------------------------------------------ 列表删除 ----
    /** 管理员删除批次：仅当没有任何已兑换卡密时物理删除（未兑换/已禁用卡密一并清理）；有兑换记录则拒绝，保留账目。 */
    public Map<String, Object> deleteBatch(long adminId, long batchId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,name,status FROM redeem_card_batch WHERE id=? FOR UPDATE", batchId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "批次不存在");
            int redeemed = jdbc.queryForObject("SELECT COUNT(*) FROM redeem_card WHERE batch_id=? AND status='REDEEMED'", Integer.class, batchId);
            if (redeemed > 0) {
                // 含已兑换记录：不抹除账目，改为管理员端软删除隐藏；未兑换卡密同时禁用，已兑换记录/流水/用户记录保留
                jdbc.update("UPDATE redeem_card SET admin_deleted=1 WHERE batch_id=?", batchId);
                jdbc.update("UPDATE redeem_card SET status='DISABLED',disabled_at=?,disabled_by=? WHERE batch_id=? AND status='UNUSED'", ts(now()), adminId, batchId);
                jdbc.update("UPDATE redeem_card_batch SET admin_deleted=1,status='VOIDED' WHERE id=?", batchId);
                audit(adminId, "HIDE_BATCH", batchId, "软删除含已兑换记录的批次 " + rows.get(0).get("name") + "（已兑换 " + redeemed + " 张，账目保留）", String.valueOf(rows.get(0).get("status")), "ADMIN_HIDDEN");
            } else {
                jdbc.update("DELETE FROM redeem_card WHERE batch_id=?", batchId);
                jdbc.update("DELETE FROM redeem_card_batch WHERE id=?", batchId);
                audit(adminId, "DELETE_BATCH", batchId, "删除批次 " + rows.get(0).get("name"), String.valueOf(rows.get(0).get("status")), "DELETED");
            }
            return Map.of("ok", true);
        });
    }

    /** 一键删除全部历史批次（未兑换的物理删除；含已兑换记录的批次软删除隐藏，已兑换账目/额度/流水保留）。 */
    public Map<String, Object> deleteAllBatches(long adminId) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM redeem_card_batch WHERE admin_deleted=0 ORDER BY id", Long.class);
        int n = 0;
        for (Long id : ids) {
            try { deleteBatch(adminId, id); n++; } catch (Exception ignored) {}
        }
        return Map.of("ok", true, "deletedBatches", n);
    }

    /** 管理员删除单张卡密：已兑换的不能删除（保留历史与额度来源），未兑换/已禁用可删除。 */
    public Map<String, Object> deleteCard(long adminId, long cardId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,status FROM redeem_card WHERE id=? FOR UPDATE", cardId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "卡密不存在");
            String st = String.valueOf(rows.get(0).get("status"));
            if ("REDEEMED".equals(st)) {
                // 已兑换：仅从管理员端软删除隐藏；数据库、用户兑换记录、额度来源与流水保留
                jdbc.update("UPDATE redeem_card SET admin_deleted=1 WHERE id=?", cardId);
                audit(adminId, "HIDE_CARD", cardId, "软删除已兑换卡密（账目/用户记录保留）", st, "ADMIN_HIDDEN");
            } else {
                jdbc.update("DELETE FROM redeem_card WHERE id=?", cardId);
                audit(adminId, "DELETE_CARD", cardId, "删除未兑换/已禁用卡密", st, "DELETED");
            }
            return Map.of("ok", true);
        });
    }

    /** 一键删除卡密列表（可按当前筛选批次数/状态/完整卡密；已兑换的软删除隐藏，未兑换/已禁用物理删除）。 */
    public Map<String, Object> deleteAllCards(long adminId, Long batchId, String status, String codeQuery) {
        StringBuilder sql = new StringBuilder("SELECT id FROM redeem_card WHERE admin_deleted=0");
        List<Object> args = new ArrayList<>();
        if (batchId != null && batchId > 0) { sql.append(" AND batch_id=?"); args.add(batchId); }
        if (status != null && !status.isBlank()) { sql.append(" AND status=?"); args.add(status.trim().toUpperCase()); }
        if (codeQuery != null && !codeQuery.isBlank()) { sql.append(" AND code_hash=?"); args.add(sha256(normalizeCode(codeQuery))); }
        sql.append(" ORDER BY id");
        List<Long> ids = jdbc.queryForList(sql.toString(), Long.class, args.toArray());
        int n = 0;
        for (Long id : ids) {
            try { deleteCard(adminId, id); n++; } catch (Exception ignored) {}
        }
        return Map.of("ok", true, "deletedCards", n);
    }

    /** 管理员删除额度授权：只能删除未消耗且未预占的授权（软删除，隐藏余额列表但保留流水审计）。 */
    public Map<String, Object> deleteGrant(long adminId, long grantId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM user_quota_grant WHERE id=? FOR UPDATE", grantId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "额度授权不存在");
            Map<String, Object> g = rows.get(0);
            int used = ((Number) g.get("used_quota")).intValue(), res = ((Number) g.get("reserved_quota")).intValue();
            if (used > 0 || res > 0) throw bad("该额度授权已消耗或预占，不能删除；请先退款/等待任务结束（保留消费流水）");
            jdbc.update("UPDATE user_quota_grant SET deleted=1,updated_at=? WHERE id=?", ts(now()), grantId);
            audit(adminId, "DELETE_GRANT", grantId, "删除未使用额度授权 user=" + g.get("user_id"), "total=" + g.get("total_quota"), "DELETED");
            return Map.of("ok", true);
        });
    }

    /** 管理员从自己的流水列表隐藏某条流水（admin_hidden=1；数据库仍保留完整审计，用户端仍可见）。 */
    public Map<String, Object> hideAdminLedger(long adminId, long ledgerId) {
        return tx.execute(s -> {
            int n = jdbc.update("UPDATE user_quota_ledger SET admin_hidden=1 WHERE id=?", ledgerId);
            if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "流水不存在");
            audit(adminId, "HIDE_LEDGER", ledgerId, "管理员端隐藏流水", "", "HIDDEN");
            return Map.of("ok", true);
        });
    }

    /** 管理员删除已释放的预占记录；排队/已确认启动记录用于额度/次数统计与审计，不能删除。 */
    public Map<String, Object> deleteLaunch(long adminId, long launchId) {
        return tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,status FROM task_launch WHERE id=? FOR UPDATE", launchId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "启动记录不存在");
            String st = String.valueOf(rows.get(0).get("status"));
            if (!"RELEASED".equals(st)) throw bad("启动记录用于额度/启动次数统计与审计，只有「已释放」的预占记录可以删除");
            jdbc.update("DELETE FROM task_launch WHERE id=?", launchId);
            audit(adminId, "DELETE_LAUNCH", launchId, "删除已释放启动记录", st, "DELETED");
            return Map.of("ok", true);
        });
    }

    /** 用户从自己的卡密兑换列表隐藏一条记录（不删除卡密/授权/流水，管理员仍可见可审计）。 */
    public Map<String, Object> hideUserRedemption(long userId, long cardId) {
        return tx.execute(s -> {
            lockUser(userId);
            int n = jdbc.update("UPDATE redeem_card SET user_hidden=1 WHERE id=? AND redeemed_by=?", cardId, userId);
            if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换记录不存在");
            return Map.of("ok", true);
        });
    }

    /** 用户从自己的额度流水列表隐藏一条流水（user_hidden=1；管理员端与数据库审计仍保留）。 */
    public Map<String, Object> hideUserLedger(long userId, long ledgerId) {
        return tx.execute(s -> {
            lockUser(userId);
            int n = jdbc.update("UPDATE user_quota_ledger SET user_hidden=1 WHERE id=? AND user_id=?", ledgerId, userId);
            if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "流水不存在");
            return Map.of("ok", true);
        });
    }

    /** 管理端/测试：查询某任务额度消费明细。 */
    public List<Map<String, Object>> taskDetails(long taskId) {
        return jdbc.query("SELECT * FROM task_quota_detail WHERE task_id=? ORDER BY id", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("taskId", rs.getLong("task_id"));
            m.put("executionId", rs.getString("execution_id"));
            m.put("courseId", rs.getString("course_id"));
            m.put("modules", rs.getString("modules"));
            m.put("quotaType", rs.getString("quota_type"));
            m.put("targetId", rs.getString("target_id"));
            m.put("grantId", rs.getLong("grant_id"));
            m.put("quantity", rs.getInt("quantity"));
            m.put("status", rs.getString("status"));
            m.put("createdAt", fmt(rs.getTimestamp("created_at")));
            m.put("updatedAt", fmt(rs.getTimestamp("updated_at")));
            return m;
        }, taskId);
    }
}
