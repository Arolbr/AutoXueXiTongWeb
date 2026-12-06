package com.superstar.web.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 配置里敏感字段（目前只有 [ai] api_key）的落库加密。
 *
 * 为什么需要它：app_config.content 是明文 JSON，任何拿到库的人
 * （备份、复制、SQL 注入、直接读表）都能直接抄走用户的 DeepSeek Key 刷自己的额度。
 *
 * 设计取舍：
 * - 密钥优先取 superstar.secret-key（环境变量/启动参数），否则落在 data/secret.key 首次生成。
 *   密钥文件和库同机时，它挡的是"库被拷走"，不是"整机被拿下"——够用且不折腾。
 * - 无前缀的历史明文照常读出（向后兼容），读到明文时惰性升级成密文。
 * - 解密失败一律当作空 Key：宁可让用户重填，也不让一个坏密文把整个配置读崩。
 */
@Component
public class SecretCipher {

    private static final String PREFIX = "enc:v1:";
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(@Value("${superstar.secret-key:}") String configured) {
        this.key = new SecretKeySpec(material(configured), "AES");
    }

    private static byte[] material(String configured) {
        try {
            if (configured != null && !configured.isBlank()) {
                return Base64.getDecoder().decode(configured.trim());
            }
            Path f = Path.of("data", "secret.key");
            if (Files.exists(f)) {
                byte[] b = Base64.getDecoder().decode(Files.readString(f, StandardCharsets.UTF_8).trim());
                if (b.length == 32) return b;
            }
            Files.createDirectories(f.getParent());
            byte[] fresh = new byte[32];
            new SecureRandom().nextBytes(fresh);
            Files.writeString(f, Base64.getEncoder().encodeToString(fresh), StandardCharsets.UTF_8);
            return fresh;
        } catch (Exception e) {
            // 密钥文件不可写时退回进程内随机密钥：本次运行照常，重启后旧密文失效（用户重填即可）
            byte[] fallback = new byte[32];
            new SecureRandom().nextBytes(fallback);
            return fallback;
        }
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 明文 → "enc:v1:base64(iv|ciphertext)"。空串保持空串。 */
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

    /** 密文 → 明文；历史明文原样返回；解不开返回空串（调用方按"未配置"处理）。 */
    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!isEncrypted(stored)) return stored;
        try {
            byte[] raw = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_LEN));
            return new String(c.doFinal(raw, IV_LEN, raw.length - IV_LEN), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 展示用掩码：sk-4061…a1b2。 */
    public static String mask(String plain) {
        if (plain == null || plain.isBlank()) return "";
        if (plain.length() <= 10) return "***";
        return plain.substring(0, 6) + "…" + plain.substring(plain.length() - 4);
    }
}
