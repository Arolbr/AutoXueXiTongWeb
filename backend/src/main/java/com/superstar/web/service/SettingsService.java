package com.superstar.web.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 系统设置：全部存在 MySQL 的 sys_setting 表里。
 * 不再依赖 application.yml 的硬编码值——改完立即生效，重启也还在。
 */
@Service
public class SettingsService {

    public record Row(String key, String value, String label, String type) {}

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
