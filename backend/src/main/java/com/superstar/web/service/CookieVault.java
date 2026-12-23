package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 学习通 Cookie 落库保护：和 AI Key 一样使用 AES-256-GCM 加密存储。
 *
 * 旧库里的明文 JSON 会在启动时自动迁移为密文；读取时兼容历史明文，避免升级中断。
 */
@Service
public class CookieVault {

    private static final Logger log = LoggerFactory.getLogger(CookieVault.class);
    private final SecretCipher cipher;
    private final AppUserMapper userMapper;
    private final ObjectMapper json = new ObjectMapper();

    public CookieVault(SecretCipher cipher, AppUserMapper userMapper) {
        this.cipher = cipher;
        this.userMapper = userMapper;
    }

    /** 加密保存 JSON 字符串（例如 {"UID":"...","_uid":"..."} 或完整 Cookie 对象）。 */
    public String seal(String rawCookies) {
        if (rawCookies == null || rawCookies.isBlank()) return "";
        if (SecretCipher.isEncrypted(rawCookies)) return rawCookies;
        return cipher.encrypt(rawCookies);
    }

    /** 解密成 JSON 节点；兼容旧版明文与已经损坏/无法解密的密文（返回空对象，绝不把密文当 JSON 抛出）。 */
    public JsonNode open(String stored) {
        if (stored == null || stored.isBlank()) return json.createObjectNode();
        String plain = SecretCipher.isEncrypted(stored) ? cipher.decrypt(stored) : stored;
        if (plain == null || plain.isBlank()) return json.createObjectNode();
        try {
            JsonNode node = json.readTree(plain);
            return node != null && node.isObject() ? node : json.createObjectNode();
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }

    /** 启动时把历史明文 cx_cookies 升级为密文，之后新增/登录写入都是密文。 */
    @PostConstruct
    public void migrateLegacy() {
        try {
            var list = userMapper.selectList(new QueryWrapper<AppUser>().isNotNull("cx_cookies"));
            int migrated = 0;
            for (AppUser u : list) {
                String raw = u.getCxCookies();
                if (raw == null || raw.isBlank() || SecretCipher.isEncrypted(raw)) continue;
                String sealed = cipher.encrypt(raw);
                userMapper.update(null, new UpdateWrapper<AppUser>()
                        .eq("id", u.getId()).set("cx_cookies", sealed));
                migrated++;
            }
            if (migrated > 0) log.info("已加密迁移 {} 个用户的学习通 Cookie", migrated);
        } catch (Exception e) {
            log.warn("学习通 Cookie 加密迁移失败（旧明文读取仍兼容）: {}", e.toString());
        }
    }
}
