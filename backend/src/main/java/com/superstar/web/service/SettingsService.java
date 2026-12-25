package com.superstar.web.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 系统设置：全部存在 MySQL 的 sys_setting 表里。
 * 不再依赖 application.yml 的硬编码值——改完立即生效，重启也还在。
 */
@Service
public class SettingsService {

    public record Row(String key, String value, String label, String type) {}

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "pool_size", "admin_account", "auto_retry_face", "auto_retry_delay",
            "max_retry", "captcha_max_try", "redeem_system_enabled");

    private static org.springframework.web.server.ResponseStatusException invalid(String key, String msg) {
        return new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "系统设置 " + key + " 不合法：" + msg);
    }

    /**
     * 管理员系统设置白名单 + 类型/范围校验（I-01）：
     * 拒绝未知键、换行/控制字符、非法数字/布尔值，所有键先整体校验通过再写库。
     */
    public Map<String, String> validateAdminUpdate(Map<String, String> body) {
        if (body == null || body.isEmpty()) throw invalid("body", "不能为空");
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : body.entrySet()) {
            String k = e.getKey();
            if (k == null || !ALLOWED_KEYS.contains(k)) throw invalid(String.valueOf(k), "不支持的设置项");
            String raw = e.getValue() == null ? "" : e.getValue().trim();
            if (k.equals("admin_account")) {
                if (raw.length() > 64 || raw.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) throw invalid(k, "包含非法字符或过长");
                out.put(k, raw);
                continue;
            }
            if ("redeem_system_enabled".equals(k)) {
                String low = raw.toLowerCase(java.util.Locale.ROOT);
                if ("1".equals(low) || "true".equals(low)) out.put(k, "1");
                else if ("0".equals(low) || "false".equals(low)) out.put(k, "0");
                else throw invalid(k, "只能是 0/1 或 true/false");
                continue;
            }
            if (!raw.matches("^\\d{1,6}$")) throw invalid(k, "必须是非负整数");
            int n;
            try { n = Integer.parseInt(raw); } catch (Exception ex) { throw invalid(k, "超出范围"); }
            int min, max;
            switch (k) {
                case "pool_size" -> { min = 1; max = 32; }
                case "auto_retry_face" -> { min = 0; max = 10; }
                case "auto_retry_delay" -> { min = 0; max = 3600; }
                case "max_retry" -> { min = 0; max = 10; }
                case "captcha_max_try" -> { min = 1; max = 20; }
                default -> { min = 0; max = 0; }
            }
            if (n < min || n > max) throw invalid(k, "超出允许范围 " + min + "~" + max);
            out.put(k, String.valueOf(n));
        }
        return out;
    }

    private final JdbcTemplate jdbc;

    public SettingsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        init();
    }

    private void init() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sys_setting (
                  `key` VARCHAR(64) NOT NULL PRIMARY KEY,
                  `value` VARCHAR(512) NOT NULL DEFAULT '',
                  `label` VARCHAR(64) DEFAULT '',
                  `type` VARCHAR(16) DEFAULT 'text'
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4""");
        seed("pool_size", "2", "同时运行任务数", "number");
        seed("admin_account", "", "管理员学习通账号", "text");
        seed("auto_retry_face", "2", "人脸失败自动重试次数", "number");
        seed("auto_retry_delay", "20", "重试等待秒数", "number");
        seed("max_retry", "2", "失败任务最多重试次数", "number");
        seed("captcha_max_try", "5", "验证码最多尝试次数", "number");
        seed("redeem_system_enabled", "0", "卡密系统启用状态", "boolean");
    }

    private void seed(String key, String value, String label, String type) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_setting WHERE `key`=?", Integer.class, key);
        if (n == null || n == 0) {
            jdbc.update("INSERT INTO sys_setting(`key`,`value`,`label`,`type`) VALUES(?,?,?,?)",
                    key, value, label, type);
        }
    }

    public String get(String key, String def) {
        List<String> rs = jdbc.queryForList("SELECT `value` FROM sys_setting WHERE `key`=?", String.class, key);
        return rs.isEmpty() || rs.get(0) == null || rs.get(0).isBlank() ? def : rs.get(0);
    }

    public int getInt(String key, int def) {
        try {
            return Integer.parseInt(get(key, String.valueOf(def)).trim());
        } catch (Exception e) {
            return def;
        }
    }

    public void put(String key, String value) {
        jdbc.update("UPDATE sys_setting SET `value`=? WHERE `key`=?", value == null ? "" : value, key);
    }

    public List<Map<String, Object>> all() {
        return jdbc.query("SELECT `key`,`value`,`label`,`type` FROM sys_setting ORDER BY `key`",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", rs.getString(1));
                    m.put("value", rs.getString(2));
                    m.put("label", rs.getString(3));
                    m.put("type", rs.getString(4));
                    return m;
                });
    }
}
