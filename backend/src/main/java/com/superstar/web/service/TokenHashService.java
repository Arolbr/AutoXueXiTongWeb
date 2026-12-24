package com.superstar.web.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

/**
 * Token 摘要存储与旧明文 Token 平滑迁移。
 *
 * - 数据库 app_user.token / admin_token 保存的是客户端 Token 的 SHA-256 十六进制摘要（64 字符）；
 * - 客户端仍持有原始 Token，请求时后端计算 SHA-256 后按摘要匹配；
 * - 启动时把旧版本遗留的明文 Token 原地转换为摘要，旧客户端无需重新登录；
 * - 新 Token 使用 SecureRandom 32 字节（64 hex，256 bit 熵）；用户 Token 与管理员 Token 分别存不同列、认证类型严格区分。
 */
@Service
public class TokenHashService {

    private static final Logger log = LoggerFactory.getLogger(TokenHashService.class);
    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate jdbc;

    public TokenHashService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void migrateLegacyPlaintextTokens() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, token, admin_token FROM app_user WHERE token IS NOT NULL OR admin_token IS NOT NULL");
            int changed = 0;
            for (Map<String, Object> r : rows) {
                long id = ((Number) r.get("id")).longValue();
                String token = r.get("token") == null ? "" : String.valueOf(r.get("token"));
                String adminToken = r.get("admin_token") == null ? "" : String.valueOf(r.get("admin_token"));
                boolean updToken = !token.isBlank() && !looksLikeHash(token);
                boolean updAdmin = !adminToken.isBlank() && !looksLikeHash(adminToken);
                if (!updToken && !updAdmin) continue;
                if (updToken && updAdmin) {
                    jdbc.update("UPDATE app_user SET token=?, admin_token=? WHERE id=?", hash(token), hash(adminToken), id);
                } else if (updToken) {
                    jdbc.update("UPDATE app_user SET token=? WHERE id=?", hash(token), id);
                } else {
                    jdbc.update("UPDATE app_user SET admin_token=? WHERE id=?", hash(adminToken), id);
                }
                changed++;
            }
            if (changed > 0) log.info("Token 摘要迁移完成：{} 个用户的明文 Token 已转换为 SHA-256 摘要（旧会话仍有效）", changed);
        } catch (Exception e) {
            log.warn("Token 摘要迁移失败: {}", e.toString());
        }
    }

    public static boolean looksLikeHash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    public static String hash(String rawToken) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((rawToken == null ? "" : rawToken).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 生成 256 bit 随机 Token（64 个小写十六进制字符），数据库只保存其哈希。 */
    public static String newToken() {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        StringBuilder sb = new StringBuilder(64);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
