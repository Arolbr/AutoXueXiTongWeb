package com.superstar.web.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.List;

/**
 * 启动时补齐缺列。
 *
 * 为什么需要：H2/MySQL 里已经有旧库时，`CREATE TABLE IF NOT EXISTS` 不会加新列，
 * 之后一插入就报 “Column not found”，很容易被误当成“启动报错”。
 * 这里按表检查一遍，缺什么补什么（幂等，可反复启动）。
 */
@Component
public class SchemaMigrator implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);

    private record Col(String table, String column, String ddl) {}

    private static final List<Col> COLS = List.of(
            new Col("task", "user_id", "ALTER TABLE task ADD COLUMN user_id BIGINT"),
            new Col("task", "retry_count", "ALTER TABLE task ADD COLUMN retry_count INT DEFAULT 0"),
            new Col("task", "priority", "ALTER TABLE task ADD COLUMN priority INT DEFAULT 0"),
            new Col("task", "priority_changed_at", "ALTER TABLE task ADD COLUMN priority_changed_at DATETIME"),
            new Col("app_user", "is_admin", "ALTER TABLE app_user ADD COLUMN is_admin INT DEFAULT 0"),
            new Col("app_user", "quota", "ALTER TABLE app_user ADD COLUMN quota INT DEFAULT 1"),
            new Col("app_user", "cx_cookies", "ALTER TABLE app_user ADD COLUMN cx_cookies LONGTEXT"),
            new Col("app_user", "banned", "ALTER TABLE app_user ADD COLUMN banned INT DEFAULT 0"),
            new Col("app_user", "device_id", "ALTER TABLE app_user ADD COLUMN device_id VARCHAR(64)"),
            new Col("app_user", "face_y4m", "ALTER TABLE app_user ADD COLUMN face_y4m VARCHAR(255)"),
            new Col("app_user", "admin_token", "ALTER TABLE app_user ADD COLUMN admin_token VARCHAR(64)"),
            new Col("app_user", "token_expires_at", "ALTER TABLE app_user ADD COLUMN token_expires_at TIMESTAMP NULL"),
            new Col("app_user", "admin_token_expires_at", "ALTER TABLE app_user ADD COLUMN admin_token_expires_at TIMESTAMP NULL"),
            new Col("app_user", "ban_flags", "ALTER TABLE app_user ADD COLUMN ban_flags VARCHAR(255)"),
            new Col("app_user", "task_window_hours", "ALTER TABLE app_user ADD COLUMN task_window_hours INT NOT NULL DEFAULT 24"),
            new Col("app_user", "task_max_launches", "ALTER TABLE app_user ADD COLUMN task_max_launches INT NOT NULL DEFAULT 0"),
            new Col("app_user", "task_max_courses", "ALTER TABLE app_user ADD COLUMN task_max_courses INT NOT NULL DEFAULT 0"),
            new Col("task", "execution_id", "ALTER TABLE task ADD COLUMN execution_id VARCHAR(64) NULL"),
            new Col("task", "started_at", "ALTER TABLE task ADD COLUMN started_at DATETIME NULL"),
            new Col("task", "user_deleted", "ALTER TABLE task ADD COLUMN user_deleted TINYINT NOT NULL DEFAULT 0"),
            new Col("task", "admin_deleted", "ALTER TABLE task ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0"),
            new Col("ip_node", "tasks", "ALTER TABLE ip_node ADD COLUMN tasks INT DEFAULT 0"),
            new Col("ip_node", "captchas", "ALTER TABLE ip_node ADD COLUMN captchas INT DEFAULT 0"),
            new Col("ip_node", "fails", "ALTER TABLE ip_node ADD COLUMN fails INT DEFAULT 0"),
            new Col("ip_node", "seconds_total", "ALTER TABLE ip_node ADD COLUMN seconds_total BIGINT DEFAULT 0"),
            new Col("ip_node", "last_used_at", "ALTER TABLE ip_node ADD COLUMN last_used_at DATETIME")
    );

    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Value("${superstar.token-ttl-hours:24}")
    private long tokenTtlHours;

    public SchemaMigrator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection c = jdbc.getDataSource().getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            for (Col col : COLS) {
                if (exists(md, col.table(), col.column())) continue;
                try {
                    jdbc.execute(col.ddl());
                    log.info("补充字段: {}.{}", col.table(), col.column());
                } catch (Exception e) {
                    log.debug("补列跳过 {}.{}: {}", col.table(), col.column(), e.toString());
                }
            }
            // 给升级前已存在但还没有过期时间的 Token 补一个统一到期时间（默认 24 小时），
            // 之后登录签发的新 Token 由 AuthController 写入各自的绝对过期时间。
            java.sql.Timestamp initialExpiry = java.sql.Timestamp.valueOf(
                    java.time.LocalDateTime.now().plusHours(Math.max(1, tokenTtlHours)));
            try {
                jdbc.update("UPDATE app_user SET token_expires_at = ? WHERE token IS NOT NULL AND token_expires_at IS NULL", initialExpiry);
                jdbc.update("UPDATE app_user SET admin_token_expires_at = ? WHERE admin_token IS NOT NULL AND admin_token_expires_at IS NULL", initialExpiry);
            } catch (Exception e) {
                log.warn("Token 过期时间初始化失败: {}", e.toString());
            }
        } catch (Exception e) {
            log.warn("结构检查失败（可忽略）: {}", e.toString());
        }
    }

    private boolean exists(DatabaseMetaData md, String table, String column) {
        String[] names = {table, table.toUpperCase()};
        for (String t : names) {
            try (ResultSet rs = md.getColumns(null, null, t, null)) {
                while (rs.next()) {
                    if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }
}
