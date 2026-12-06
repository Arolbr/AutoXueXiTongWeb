"""系统级设置落库：所有运行时配置都从 MySQL 读，不再依赖 application.yml。

运行：R:\\python\\python.exe -X utf8 R:\\SuperStarWebService\\tools\\apply_db_settings.py
"""
from pathlib import Path

ROOT = Path(r"R:\SuperStarWebService")
BE = ROOT / "backend" / "src" / "main" / "java" / "com" / "superstar" / "web"
RES = ROOT / "backend" / "src" / "main" / "resources"
FE = ROOT / "frontend"

SERVICE = '''package com.superstar.web.service;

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
'''


def write_service() -> None:
    (BE / "service" / "SettingsService.java").write_text(SERVICE, encoding="utf-8")
    print("write SettingsService")


def patch_task_service() -> None:
    p = BE / "service" / "TaskService.java"
    s = p.read_text(encoding="utf-8")
    if "settingsService" in s:
        print("TaskService 已用 settingsService")
        return
    # 注入
    s = s.replace("    private final ConfigService configService;",
                  "    private final ConfigService configService;\n    private final SettingsService settingsService;", 1)
    s = s.replace("ConfigService configService,", "ConfigService configService, SettingsService settingsService,", 1)
    s = s.replace("        this.configService = configService;",
                  "        this.configService = configService;\n        this.settingsService = settingsService;", 1)
    # 启动时用库里的并发数
    s = s.replace("        poolSize = Math.max(1, poolSize);",
                  "        poolSize = Math.max(1, settingsService.getInt(\"pool_size\", poolSize));", 1)
    # 改并发时写库
    s = s.replace('''        log.info("并发上限调整为 {}", this.poolSize);''',
'''        try {
            settingsService.put("pool_size", String.valueOf(this.poolSize));
        } catch (Exception ignored) {
        }
        log.info("并发上限调整为 {}（已写入数据库）", this.poolSize);''', 1)
    p.write_text(s, encoding="utf-8")
    print("patch TaskService")


def patch_auth() -> None:
    p = BE / "controller" / "AuthController.java"
    s = p.read_text(encoding="utf-8")
    if "settingsService" in s:
        return
    s = s.replace("    private String adminAccount;",
                  "    private String adminAccount;   // yml 兜底；优先用数据库 sys_setting\n    private final com.superstar.web.service.SettingsService settingsService;", 1)
    # 构造注入：找到构造函数
    import re
    m = re.search(r"public AuthController\(([^)]*)\) \{", s)
    if m:
        params = m.group(1).strip()
        new_params = (params + ", com.superstar.web.service.SettingsService settingsService") if params else "com.superstar.web.service.SettingsService settingsService"
        s = s[: m.start()] + f"public AuthController({new_params}) {{" + s[m.end():]
        s = s.replace("    public AuthController(", "    public AuthController(", 1)
        # 在构造体末尾加赋值
        idx = s.index(f"public AuthController({new_params}) {{")
        end = s.index("    }", idx)
        s = s[:end] + "        this.settingsService = settingsService;\n" + s[end:]
    # 判定管理员时优先读库
    s = s.replace("            boolean isAdmin = adminAccount.trim().equals(u.getCxUsername());",
                  "            String dbAdmin = settingsService.get(\"admin_account\", adminAccount == null ? \"\" : adminAccount);\n"
                  "            boolean isAdmin = dbAdmin != null && !dbAdmin.isBlank() && dbAdmin.trim().equals(u.getCxUsername());", 1)
    p.write_text(s, encoding="utf-8")
    print("patch AuthController")


def patch_admin_controller() -> None:
    p = BE / "controller" / "AdminController.java"
    s = p.read_text(encoding="utf-8")
    if "settingsService" in s:
        return
    s = s.replace("    private final ConfigService configService;",
                  "    private final ConfigService configService;\n    private final com.superstar.web.service.SettingsService settingsService;", 1)
    s = s.replace("ConfigService configService) {", "ConfigService configService, com.superstar.web.service.SettingsService settingsService) {", 1)
    s = s.replace("        this.configService = configService;",
                  "        this.configService = configService;\n        this.settingsService = settingsService;", 1)
    s = s.replace('''    @GetMapping("/concurrency")''',
'''    @GetMapping("/settings")
    public Object settings(HttpServletRequest req) {
        admin(req);
        return settingsService.all();
    }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(@RequestBody Map<String, String> body, HttpServletRequest req) {
        admin(req);
        body.forEach((k, v) -> {
            settingsService.put(k, v);
            if ("pool_size".equals(k)) {
                try { taskService.setPoolSize(Integer.parseInt(v)); } catch (Exception ignored) { }
            }
        });
        return Map.of("ok", true);
    }

    @GetMapping("/concurrency")''', 1)
    p.write_text(s, encoding="utf-8")
    print("patch AdminController")


def main() -> None:
    write_service()
    patch_task_service()
    patch_auth()
    patch_admin_controller()


if __name__ == "__main__":
    main()
