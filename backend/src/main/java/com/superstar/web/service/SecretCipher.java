package com.superstar.web.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.ArrayList;

/**
 * 配置里敏感字段（目前只有 [ai] api_key）的落库加密。
 *
 * 存储位置：
 * - 用户配置整份 JSON 存在 MySQL 的 app_config.content 里；其中 [ai] api_key 经 AES-256-GCM 加密后写成
 *   "enc:v1:base64(iv|ciphertext)"，不会以明文落库。
 * - 加密主密钥优先取 superstar.secret-key（环境变量 / 启动参数，必须 Base64 的 32 字节）。
 *   没配时自动生成并保存到同一个 MySQL 的 sys_secret 表（只存主密钥，不通过任何设置接口返回）。
 *   这样清理 data 目录（cookies / chrome profile / 旧 secret.key / 日志）不会再让已保存的 AI Key 解不开。
 * - 兼容旧版 data/secret.key：首次升级如果没有数据库主密钥，会把已有 data/secret.key 收编进数据库；
 *   如果外部主密钥与旧文件不同，解密时会回退尝试旧文件密钥，读到时惰性用新主密钥重写密文。
 * - 解密失败一律当作空 Key，不让坏密文把整个配置读崩；用户重新填写后会立即用当前主密钥加密入库。
 */
@Component
public class SecretCipher {

    private static final Logger log = LoggerFactory.getLogger(SecretCipher.class);
    private static final String PREFIX = "enc:v1:";
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final String DB_KEY_NAME = "ai_api_key_master_v1";
    private static final String DB_TABLE = "sys_secret";

    private final SecretKey key;
    /** 密钥轮换时的旧主密钥（只用于解密历史密文，重新保存时会用当前主密钥加密）。 */
    private final List<SecretKey> previousKeys = new ArrayList<>();
    /** 旧版 data/secret.key（仅用于兼容迁移，不再作为首选存储）。 */
    private final SecretKey legacyKey;
    private final SecureRandom random = new SecureRandom();
    private final JdbcTemplate jdbc;

    /** 兼容旧测试/手工构造：默认开发模式（允许 sys_secret 自动初始化）。 */
    public SecretCipher(String configured, JdbcTemplate jdbc) {
        this(configured, "", false, "", "", jdbc);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SecretCipher(
            @Value("${superstar.secret-key:${SUPERSTAR_SECRET_KEY:}}") String configured,
            @Value("${superstar.secret-key-previous:${SUPERSTAR_SECRET_KEY_PREVIOUS:}}") String previous,
            @Value("${superstar.require-external-secret:false}") boolean requireExternal,
            @Value("${spring.profiles.active:}") String profiles,
            @Value("${superstar.env:${SUPERSTAR_ENV:}}") String env,
            JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        boolean production = requireExternal
                || (profiles != null && profiles.toLowerCase().contains("prod"))
                || "production".equalsIgnoreCase(env == null ? "" : env.trim())
                || "prod".equalsIgnoreCase(env == null ? "" : env.trim());
        if (production && (configured == null || configured.isBlank())) {
            throw new IllegalStateException(
                    "生产环境必须通过环境变量 SUPERSTAR_SECRET_KEY（或 superstar.secret-key）提供外部主密钥："
                            + "必须是 Base64 编码的 32 字节密钥，不能再把主密钥自动保存到业务数据库 sys_secret");
        }
        byte[] primary = material(configured);
        this.key = new SecretKeySpec(primary, "AES");
        if (previous != null && !previous.isBlank()) {
            for (String part : previous.split(",")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                byte[] b = decodeKey(p);
                if (b == null || b.length != 32) {
                    throw new IllegalArgumentException("superstar.secret-key-previous 必须是逗号分隔的 Base64 编码 32 字节旧密钥");
                }
                this.previousKeys.add(new SecretKeySpec(b, "AES"));
            }
        }
        byte[] legacyBytes = readFileKey();
        this.legacyKey = (legacyBytes != null && !Arrays.equals(legacyBytes, primary))
                ? new SecretKeySpec(legacyBytes, "AES") : null;
    }

    private byte[] material(String configured) {
        if (configured != null && !configured.isBlank()) {
            byte[] b = decodeKey(configured.trim());
            if (b == null || b.length != 32) {
                throw new IllegalArgumentException("superstar.secret-key 必须是 Base64 编码的 32 字节密钥");
            }
            return b;
        }
        // 没有外部主密钥时，数据库里的 sys_secret 就是唯一权威密钥。
        // 数据库不可用 / 密钥损坏时直接失败，绝不能悄悄生成临时密钥继续跑（否则旧密文会被当成“未配置”甚至被覆盖）。
        return databaseMaterial();
    }

    /** 主密钥优先从 MySQL sys_secret 读取；没有则收编旧 data/secret.key，或生成新密钥后再读回权威值。 */
    private byte[] databaseMaterial() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS " + DB_TABLE + " ("
                + "secret_name VARCHAR(64) NOT NULL PRIMARY KEY,"
                + "secret_value VARCHAR(512) NOT NULL,"
                + "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        byte[] existing = readDbKey();
        if (existing != null) return existing;

        byte[] legacy = readFileKey();
        byte[] fresh;
        if (legacy != null) {
            fresh = legacy;
        } else {
            fresh = new byte[32];
            new SecureRandom().nextBytes(fresh);
        }
        String b64 = Base64.getEncoder().encodeToString(fresh);
        // 并发启动时可能另一个实例已经先写入：INSERT IGNORE 后以数据库里的值为准
        jdbc.update("INSERT IGNORE INTO " + DB_TABLE + " (secret_name, secret_value) VALUES (?, ?)",
                DB_KEY_NAME, b64);
        byte[] stored = readDbKey();
        if (stored == null) throw new IllegalStateException("加密主密钥写入 sys_secret 失败");
        if (legacy != null && Arrays.equals(stored, legacy)) {
            log.info("加密主密钥已从 data/secret.key 迁移到数据库 sys_secret，之后清理 data 不再影响已保存的 AI Key");
        }
        return stored;
    }

    private byte[] readDbKey() {
        List<String> rows = jdbc.queryForList(
                "SELECT secret_value FROM " + DB_TABLE + " WHERE secret_name = ?", String.class, DB_KEY_NAME);
        if (rows == null || rows.isEmpty()) return null;
        String stored = rows.get(0);
        if (stored == null || stored.isBlank()) return null;
        byte[] b = decodeKey(stored.trim());
        if (b == null || b.length != 32) {
            throw new IllegalStateException("sys_secret 里的加密主密钥不是有效的 32 字节 Base64");
        }
        return b;
    }

    private static byte[] decodeKey(String input) {
        try {
            return Base64.getDecoder().decode(input);
        } catch (Exception e) {
            return null;
        }
    }

    /** 读取旧版 data/secret.key（只读，不再主动写这个文件）。 */
    private static byte[] readFileKey() {
        try {
            Path f = Path.of("data", "secret.key");
            if (!Files.exists(f)) return null;
            byte[] b = decodeKey(Files.readString(f, StandardCharsets.UTF_8).trim());
            return (b != null && b.length == 32) ? b : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 明文 → "enc:v1:base64(iv|ciphertext)"。空串保持空串；始终使用当前主密钥加密。 */
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            byte[] iv = new byte[IV_LEN];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    private static String decryptWith(SecretKey k, String stored) {
        if (k == null) return null;
        try {
            byte[] raw = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (raw.length <= IV_LEN) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, raw, 0, IV_LEN));
            return new String(c.doFinal(raw, IV_LEN, raw.length - IV_LEN), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** 密文 → 明文：依次尝试当前主密钥、旧版 data/secret.key；历史明文原样返回；失败返回空串。 */
    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!isEncrypted(stored)) return stored;
        String plain = decryptWith(key, stored);
        if (plain != null) return plain;
        for (SecretKey old : previousKeys) {
            plain = decryptWith(old, stored);
            if (plain != null) return plain;
        }
        if (legacyKey != null) {
            plain = decryptWith(legacyKey, stored);
            if (plain != null) return plain;
        }
        return "";
    }

    /** 当前主密钥是否能解开这段密文（用于判断是否需要从旧文件密钥重加密迁移）。 */
    public boolean decryptsWithPrimary(String stored) {
        if (!isEncrypted(stored)) return true;
        return decryptWith(key, stored) != null;
    }

    /** 展示用掩码：sk-4061…a1b2。 */
    public static String mask(String plain) {
        if (plain == null || plain.isBlank()) return "";
        if (plain.length() <= 10) return "***";
        return plain.substring(0, 6) + "…" + plain.substring(plain.length() - 4);
    }
}
