package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.entity.AppConfig;
import com.superstar.web.mapper.AppConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

/**
 * 配置按账号存 MySQL，内容是 JSON（不是 ini 文本）。
 * 前端只提交开关/下拉，ini 由 IniBuilder 生成。
 *
 * 落库时 [ai] api_key 一律加密（SecretCipher）；读出来是明文，
 * 因此 IniBuilder / 任务回填这些调用方拿到的仍然是能直接用的 Key。
 */
@Service
public class ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);
    private static final String PREFIX = "acc:";

    private final AppConfigMapper mapper;
    private final SecretCipher cipher;
    private final ObjectMapper json = new ObjectMapper();

    public ConfigService(AppConfigMapper mapper, SecretCipher cipher) {
        this.mapper = mapper;
        this.cipher = cipher;
    }

    private static String key(String account) {
        return PREFIX + account;
    }

    public JsonNode get(String account) {
        AppConfig c = find(key(account == null ? "" : account));
        if (c == null || c.getContent() == null || c.getContent().isBlank()) {
            return json.createObjectNode();
        }
        JsonNode parsed;
        try {
            parsed = json.readTree(c.getContent());
        } catch (Exception e) {
            return json.createObjectNode();
        }
        if (!parsed.isObject()) return json.createObjectNode();
        ObjectNode cfg = (ObjectNode) parsed;
        JsonNode ai = cfg.get("ai");
        if (ai instanceof ObjectNode aiObj) {
            String stored = aiObj.path("api_key").asText("");
            if (!stored.isEmpty()) {
                String plain = cipher.decrypt(stored);
                aiObj.put("api_key", plain);
                boolean legacyPlain = !SecretCipher.isEncrypted(stored);
                boolean needsReencrypt = legacyPlain
                        || (!plain.isEmpty() && !cipher.decryptsWithPrimary(stored));
                if (!plain.isEmpty() && needsReencrypt) {
                    // 历史明文，或密文来自旧版 data/secret.key：读到就顺手用当前数据库主密钥重写
                    upgradeToEncrypted(c, cfg);
                }
            }
        }
        return cfg;
    }

    public void save(String account, JsonNode cfg) {
        ObjectNode out = cfg != null && cfg.isObject()
                ? ((ObjectNode) cfg).deepCopy() : json.createObjectNode();
        JsonNode ai = out.get("ai");
        if (ai instanceof ObjectNode aiObj) {
            String incoming = aiObj.path("api_key").asText("");
            if (looksMasked(incoming)) {
                // 前端回传的是掩码（sk-4061…a1b2），别拿它覆盖真 Key
                aiObj.put("api_key", currentPlainKey(account));
            }
            String plain = aiObj.path("api_key").asText("");
            if (!plain.isEmpty()) {
                aiObj.put("api_key", cipher.encrypt(plain));
            }
        }
        // 高级设置只认白名单里的键，并且任何敏感字段都不许从这里进库
        sanitizeAdv(out);
        upsert(key(account), out.toString());
    }

    /** 敏感键片段：命中就不允许出现在 adv 里（adv 是明文 JSON，进来就等于绕过加密）。 */
    private static final java.util.List<String> SENSITIVE_PARTS =
            java.util.List.of("api_key", "apikey", "password", "passwd", "token", "secret", "cookie");

    /** 就地清理 adv：非白名单键、以及任何看起来像凭据的键，全部丢掉。 */
    private static void sanitizeAdv(ObjectNode cfg) {
        JsonNode adv = cfg.get("adv");
        if (!(adv instanceof ObjectNode advObj)) return;
        java.util.List<String> drop = new java.util.ArrayList<>();
        advObj.fieldNames().forEachRemaining(name -> {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            boolean sensitive = SENSITIVE_PARTS.stream().anyMatch(lower::contains);
            if (sensitive || !SettingsSchema.ALLOWED_KEYS.contains(name)) {
                drop.add(name);
            }
        });
        for (String d : drop) advObj.remove(d);
    }

    /** 只更新 AI 部分（Key 弹窗保存时用）。 */
    public void saveAiKey(String account, String apiKey, String model) {
        ObjectNode cfg = (ObjectNode) get(account);
        ObjectNode ai = cfg.has("ai") ? (ObjectNode) cfg.get("ai") : cfg.putObject("ai");
        ai.put("api_key", apiKey);
        ai.put("model", model);
        save(account, cfg);
    }

    /** 只修改已配置用户的模型，保留数据库里的加密 API Key（不要求用户重新输入 Key）。 */
    public void saveAiModel(String account, String model) {
        ObjectNode cfg = (ObjectNode) get(account);
        ObjectNode ai = cfg.has("ai") ? (ObjectNode) cfg.get("ai") : cfg.putObject("ai");
        ai.put("model", model);
        save(account, cfg);
    }

    public boolean hasAiKey(String account) {
        return !get(account).path("ai").path("api_key").asText("").isBlank();
    }

    /** 给前端看的视图：Key 只给掩码，绝不回传明文。 */
    public Map<String, Object> view(String account) {
        JsonNode node = get(account);
        ObjectNode cfg = node.isObject() ? ((ObjectNode) node).deepCopy() : json.createObjectNode();
        // 历史脏数据也别回显：adv 里若混进过明文 Key，这里先清掉
        sanitizeAdv(cfg);
        JsonNode ai = cfg.get("ai");
        String plain = ai == null ? "" : ai.path("api_key").asText("");
        if (ai instanceof ObjectNode aiObj) {
            aiObj.put("api_key", SecretCipher.mask(plain));
        }
        Map<String, Object> m = new HashMap<>();
        m.put("account", account == null ? "" : account);
        m.put("config", cfg);
        m.put("aiConfigured", !plain.isBlank());
        m.put("aiKeyMasked", SecretCipher.mask(plain));
        return m;
    }

    /** 当前生效的明文 Key（内部用；落库值已加密）。 */
    public String currentPlainKey(String account) {
        return get(account).path("ai").path("api_key").asText("");
    }

    private static boolean looksMasked(String v) {
        return v != null && (v.contains("…") || v.contains("***"));
    }

    private void upsert(String scope, String body) {
        AppConfig c = find(scope);
        if (c == null) {
            c = new AppConfig();
            c.setScope(scope);
            c.setContent(body);
            c.setUpdatedAt(LocalDateTime.now());
            mapper.insert(c);
        } else {
            c.setContent(body);
            c.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(c);
        }
    }

    /** 把一份明文 Key 的配置就地加密重写（只改 content，不动语义）。 */
    private void upgradeToEncrypted(AppConfig stored, JsonNode plainCfg) {
        try {
            ObjectNode copy = ((ObjectNode) plainCfg).deepCopy();
            JsonNode ai = copy.get("ai");
            if (ai instanceof ObjectNode aiObj) {
                String plain = aiObj.path("api_key").asText("");
                if (plain.isEmpty()) return;
                aiObj.put("api_key", cipher.encrypt(plain));
            }
            stored.setContent(copy.toString());
            stored.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(stored);
            log.info("配置 {} 的 api_key 已用当前数据库主密钥重新加密保存", stored.getScope());
        } catch (Exception e) {
            log.warn("api_key 加密升级失败（保留原值，下次读取再试）: {}", e.toString());
        }
    }

    private AppConfig find(String scope) {
        return mapper.selectOne(new QueryWrapper<AppConfig>().eq("scope", scope).last("limit 1"));
    }

    /**
     * 历史脏数据迁移：以前的 adv 没有白名单，可能存进了明文 Key 或任意野键。
     * 启动时扫一遍，把不该有的键清掉（清理后会打 warn，方便确认）。
     */
    @jakarta.annotation.PostConstruct
    public void migrateLegacyAdv() {
        try {
            for (AppConfig c : mapper.selectList(null)) {
                String body = c.getContent();
                if (body == null || !body.contains("\"adv\"")) continue;
                JsonNode parsed;
                try {
                    parsed = json.readTree(body);
                } catch (Exception e) {
                    continue;
                }
                if (!(parsed instanceof ObjectNode obj)) continue;
                String before = obj.toString();
                sanitizeAdv(obj);
                String after = obj.toString();
                if (!before.equals(after)) {
                    c.setContent(after);
                    c.setUpdatedAt(LocalDateTime.now());
                    mapper.updateById(c);
                    log.warn("配置 {} 的高级设置里发现未授权/敏感键，已清理", c.getScope());
                }
            }
        } catch (Exception e) {
            log.warn("高级设置迁移失败: {}", e.toString());
        }
    }
}
