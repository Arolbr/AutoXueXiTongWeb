package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.superstar.web.entity.AppConfig;
import com.superstar.web.mapper.AppConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.regex.Pattern;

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
    private static final java.util.Set<String> ALLOWED_TOP_KEYS = java.util.Set.of(
            "adv", "password", "course_ids", "do_video", "do_document", "do_audio", "do_quiz",
            "do_homework", "parallel", "playback_rate", "ai", "vision");

    private final AppConfigMapper mapper;
    private final SecretCipher cipher;
    private final String visionAllowedHosts;
    private final ObjectMapper json = new ObjectMapper();

    @org.springframework.beans.factory.annotation.Autowired
    public ConfigService(AppConfigMapper mapper, SecretCipher cipher) {
        this(mapper, cipher, System.getenv("SUPERSTAR_VISION_ALLOWED_HOSTS"));
    }

    ConfigService(AppConfigMapper mapper, SecretCipher cipher, String visionAllowedHosts) {
        this.mapper = mapper;
        this.cipher = cipher;
        this.visionAllowedHosts = visionAllowedHosts == null ? "" : visionAllowedHosts;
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
        JsonNode vis = cfg.get("vision");
        if (vis instanceof ObjectNode visObj) {
            String stored = visObj.path("api_key").asText("");
            if (!stored.isEmpty()) {
                String plain = cipher.decrypt(stored);
                visObj.put("api_key", plain);
                boolean legacyPlain = !SecretCipher.isEncrypted(stored);
                boolean needsReencrypt = legacyPlain
                        || (!plain.isEmpty() && !cipher.decryptsWithPrimary(stored));
                if (!plain.isEmpty() && needsReencrypt) upgradeToEncrypted(c, cfg);
            }
        }
        // 丢弃历史遗留的未知顶层字段，避免旧脏数据导致后续保存一直被拒
        java.util.List<String> unknown = new java.util.ArrayList<>();
        cfg.fieldNames().forEachRemaining(k -> { if (!ALLOWED_TOP_KEYS.contains(k)) unknown.add(k); });
        for (String k : unknown) ((ObjectNode) cfg).remove(k);
        return cfg;
    }

    public void save(String account, JsonNode cfg) {
        if (cfg == null || !cfg.isObject()) throw badConfig("配置必须是 JSON 对象");
        ObjectNode out = ((ObjectNode) cfg).deepCopy();
        validateForUse(out);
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
        JsonNode vis = out.get("vision");
        if (vis instanceof ObjectNode visObj) {
            String incoming = visObj.path("api_key").asText("");
            if (looksMasked(incoming)) {
                visObj.put("api_key", currentVision(account).apiKey());
            }
            String plainV = visObj.path("api_key").asText("");
            if (!plainV.isEmpty()) visObj.put("api_key", cipher.encrypt(plainV));
        }
        upsert(key(account), out.toString());
    }

    /**
     * 部分更新配置：只合并请求中出现的字段（嵌套对象递归合并），未提交的字段保持原值；
     * 不再像旧版那样整份替换，避免漏传字段把已有配置清空。未知顶层字段直接 400。
     */
    public void merge(String account, JsonNode patch) {
        if (patch == null || !patch.isObject()) throw badConfig("配置必须是 JSON 对象");
        java.util.Iterator<String> names = patch.fieldNames();
        while (names.hasNext()) {
            String top = names.next();
            if (!ALLOWED_TOP_KEYS.contains(top)) throw badConfig("配置包含不允许的字段：" + top);
        }
        JsonNode cur = get(account);
        ObjectNode merged = cur != null && cur.isObject() ? ((ObjectNode) cur).deepCopy() : json.createObjectNode();
        mergeObjects(merged, (ObjectNode) patch);
        save(account, merged);
    }

    private static void mergeObjects(ObjectNode target, ObjectNode patch) {
        patch.fields().forEachRemaining(e -> {
            JsonNode incoming = e.getValue();
            JsonNode old = target.get(e.getKey());
            if (incoming != null && incoming.isObject() && old != null && old.isObject()) {
                mergeObjects((ObjectNode) old, (ObjectNode) incoming);
            } else {
                target.set(e.getKey(), incoming == null ? null : incoming.deepCopy());
            }
        });
    }

    private static ResponseStatusException badConfig(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static boolean hasControl(String v) {
        return v != null && v.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
    }

    private static final Pattern COURSE_ID = Pattern.compile("^[A-Za-z0-9_.:\\-]{1,200}$");

    /**
     * 严格校验并规范化配置（M-01 修复核心）：
     * 拒绝 adv 中未知/敏感键、按 schema 校验类型与范围、拒绝任何控制字符/换行、限制 course_ids。
     * 任何非法输入直接 400，不会落库、不会拼进 config.ini。
     */
    public void validateForUse(ObjectNode cfg) {
        if (cfg == null) throw badConfig("配置必须是 JSON 对象");
        java.util.Iterator<String> topNames = cfg.fieldNames();
        while (topNames.hasNext()) {
            String top = topNames.next();
            if (!ALLOWED_TOP_KEYS.contains(top)) throw badConfig("配置包含不允许的字段：" + top);
        }
        JsonNode adv = cfg.get("adv");
        if (adv != null && !adv.isNull()) {
            if (!(adv instanceof ObjectNode advObj)) throw badConfig("高级设置格式不正确");
            Iterator<String> names = advObj.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!SettingsSchema.ALLOWED_KEYS.contains(name)) {
                    throw badConfig("高级设置包含不允许的配置项：" + name);
                }
            }
            try {
                SettingsSchema.normalizeAdv(advObj);
            } catch (IllegalArgumentException e) {
                throw badConfig(e.getMessage());
            }
        }
        if (cfg.has("password")) {
            JsonNode p = cfg.get("password");
            if (!p.isTextual()) throw badConfig("密码配置格式错误");
            String v = p.textValue();
            if (v.length() > 512 || hasControl(v)) throw badConfig("密码配置包含非法字符");
        }
        JsonNode ids = cfg.get("course_ids");
        if (ids != null && !ids.isNull()) {
            if (!ids.isArray()) throw badConfig("课程列表格式错误");
            if (ids.size() > 500) throw badConfig("课程数量过多");
            for (JsonNode id : ids) {
                if (!id.isTextual()) throw badConfig("课程 ID 必须是字符串");
                String v = id.textValue();
                if (!COURSE_ID.matcher(v).matches()) throw badConfig("课程 ID 格式不合法：" + v);
            }
        }
        for (String f : java.util.List.of("do_video", "do_document", "do_audio", "do_quiz", "do_homework", "parallel")) {
            if (!cfg.has(f)) continue;
            JsonNode n = cfg.get(f);
            if (n.isBoolean()) continue;
            if (n.isTextual() && ("true".equalsIgnoreCase(n.textValue()) || "false".equalsIgnoreCase(n.textValue()))) {
                cfg.set(f, BooleanNode.valueOf(Boolean.parseBoolean(n.textValue())));
                continue;
            }
            throw badConfig("任务开关 " + f + " 必须是布尔值");
        }
        if (cfg.has("playback_rate")) {
            JsonNode n = cfg.get("playback_rate");
            if (!n.isNumber() && !n.isTextual()) throw badConfig("播放倍速必须是数字");
            BigDecimal rate;
            try { rate = new BigDecimal(n.asText().trim()); }
            catch (Exception e) { throw badConfig("播放倍速必须是数字"); }
            if (rate.compareTo(new BigDecimal("0.25")) < 0 || rate.compareTo(new BigDecimal("8")) > 0) {
                throw badConfig("播放倍速超出允许范围（0.25~8）");
            }
            cfg.set("playback_rate", DoubleNode.valueOf(rate.doubleValue()));
        }
        JsonNode ai = cfg.get("ai");
        if (ai != null && !ai.isNull()) {
            if (!(ai instanceof ObjectNode aiObj)) throw badConfig("AI 配置格式错误");
            if (aiObj.has("api_key")) {
                JsonNode k = aiObj.get("api_key");
                if (!k.isTextual()) throw badConfig("API Key 格式错误");
                if (k.textValue().length() > 512 || hasControl(k.textValue())) throw badConfig("API Key 包含非法字符");
            }
            if (aiObj.has("model")) {
                JsonNode m = aiObj.get("model");
                if (!m.isTextual()) throw badConfig("AI 模型格式错误");
                String mv = m.textValue().trim();
                if (!mv.isEmpty() && !"deepseek-chat".equals(mv) && !"deepseek-reasoner".equals(mv)) {
                    throw badConfig("不支持的 AI 模型");
                }
                aiObj.put("model", mv);
            }
            // 防止旧/手工客户端通过 ai 提交服务地址覆盖硬编码端点
            if (aiObj.has("base_url")) throw badConfig("AI 接口地址不允许由用户配置");
        }
        JsonNode vis = cfg.get("vision");
        if (vis != null && !vis.isNull()) {
            if (!(vis instanceof ObjectNode visObj)) throw badConfig("视觉模型配置格式错误");
            Iterator<String> vn = visObj.fieldNames();
            while (vn.hasNext()) {
                String name = vn.next();
                if (!java.util.List.of("base_url", "model", "api_key").contains(name)) {
                    throw badConfig("视觉模型配置包含不允许的字段：" + name);
                }
            }
            String baseUrl = visObj.path("base_url").asText("").trim();
            String model = visObj.path("model").asText("").trim();
            String key = visObj.path("api_key").asText("");
            if (!baseUrl.isEmpty()) validateVisionBaseUrl(baseUrl);
            if (baseUrl.length() > 500 || model.length() > 120 || key.length() > 512
                    || hasControl(baseUrl) || hasControl(model) || hasControl(key)) {
                throw badConfig("视觉模型配置包含非法字符或过长");
            }
            visObj.put("base_url", baseUrl);
            visObj.put("model", model);
        }
    }

    /** 视觉模型配置（用户高级设置）：接口地址 SSRF 校验 + 模型/Key 校验。 */
    public record VisionConfig(String baseUrl, String model, String apiKey) {}

    private boolean visionHostAllowlisted(String host) {
        String raw = visionAllowedHosts;
        if (raw == null || raw.isBlank()) return false;
        for (String s : raw.split(",")) {
            if (s.trim().equalsIgnoreCase(host)) return true;
        }
        return false;
    }

    private static boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$");
    }

    private void validateVisionBaseUrl(String url) {
        if (hasControl(url) || url.length() > 500) throw badConfig("视觉模型 Base URL 不合法");
        java.net.URI uri;
        try { uri = new java.net.URI(url); }
        catch (Exception e) { throw badConfig("视觉模型 Base URL 不是合法地址"); }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        String host = uri.getHost();
        if (!("http".equals(scheme) || "https".equals(scheme)) || host == null || host.isBlank()
                || uri.getRawUserInfo() != null) {
            throw badConfig("视觉模型 Base URL 只允许公网 http(s) 地址");
        }
        host = host.toLowerCase(java.util.Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isBlank()) throw badConfig("视觉模型 Base URL 主机地址不合法");
        if (visionHostAllowlisted(host)) return;
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")) {
            throw badConfig("视觉模型 Base URL 不允许指向本机/内网地址（如确需本机 Ollama，请管理员设置 SUPERSTAR_VISION_ALLOWED_HOSTS）");
        }
        // 不管主机名是点分 IP、十进制/十六进制 IP 还是普通域名，都统一解析并检查所有地址，
        // 防止 2130706433、0x7f000001、localhost.、nip.io 等绕过 Java 侧 SSRF 校验。
        try {
            java.net.InetAddress[] addrs = java.net.InetAddress.getAllByName(host);
            if (addrs.length == 0) throw new java.net.UnknownHostException("empty");
            for (java.net.InetAddress addr : addrs) {
                if (isForbiddenAddress(addr)) {
                    throw badConfig("视觉模型 Base URL 不允许指向本机/内网/保留/元数据地址");
                }
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw badConfig("视觉模型 Base URL 主机地址无法解析或不合法");
        }
    }

    private static boolean isForbiddenAddress(java.net.InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isSiteLocalAddress()
                || a.isLinkLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int x0 = b[0] & 0xFF, x1 = b[1] & 0xFF, x2 = b[2] & 0xFF, x3 = b[3] & 0xFF;
            return x0 == 0 || x0 == 10 || x0 == 127
                    || (x0 == 100 && x1 >= 64 && x1 <= 127)      // 100.64/10 CGNAT
                    || (x0 == 169 && x1 == 254)                  // link-local / metadata
                    || (x0 == 172 && x1 >= 16 && x1 <= 31)
                    || (x0 == 192 && x1 == 168)
                    || (x0 == 192 && x1 == 0 && x2 == 2)
                    || (x0 == 198 && (x1 == 18 || x1 == 19))
                    || (x0 == 198 && x1 == 51 && x2 == 100)
                    || (x0 == 203 && x1 == 0 && x2 == 113)
                    || x0 >= 224;
        }
        if (b.length == 16) {
            int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return true; // fc00::/7 unique local
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return true; // fe80::/10 link local
            if (b0 == 0xFF) return true; // multicast
            if (b0 == 0x20 && b1 == 0x01 && (b[2] & 0xFF) == 0x0D && (b[3] & 0xFF) == 0xB8) return true; // 2001:db8::/32
            // IPv4-mapped IPv6 ::ffff:a.b.c.d
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
                try {
                    byte[] v4 = java.util.Arrays.copyOfRange(b, 12, 16);
                    return isForbiddenAddress(java.net.InetAddress.getByAddress(v4));
                } catch (Exception ignored) { return true; }
            }
        }
        return false;
    }

    /** 当前用户的视觉模型配置（解密后的明文，仅执行任务时内部使用）。 */
    public VisionConfig currentVision(String account) {
        JsonNode v = get(account).path("vision");
        return new VisionConfig(v.path("base_url").asText("").trim(),
                v.path("model").asText("").trim(), v.path("api_key").asText(""));
    }

    /** 保存用户的视觉模型配置：apiKey 留空则保留原有已保存 Key；Key 落库加密，绝不回读明文给前端。 */
    public void saveVision(String account, String baseUrl, String model, String apiKey) {
        VisionConfig old = currentVision(account);
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) key = old.apiKey();
        if (key.isEmpty()) throw badConfig("请填写视觉模型 API Key");
        String b = baseUrl == null ? "" : baseUrl.trim();
        String m = model == null ? "" : model.trim();
        if (b.isEmpty()) throw badConfig("请填写视觉模型 Base URL");
        if (m.isEmpty()) throw badConfig("请填写视觉模型名称");
        ObjectNode cfg = (ObjectNode) get(account);
        ObjectNode v = cfg.has("vision") && cfg.get("vision").isObject() ? (ObjectNode) cfg.get("vision") : cfg.putObject("vision");
        v.put("base_url", b);
        v.put("model", m);
        v.put("api_key", key);
        save(account, cfg);
    }

    /** 清除用户视觉模型配置（高级设置里的停用/清空按钮）。 */
    public void clearVision(String account) {
        ObjectNode cfg = (ObjectNode) get(account);
        cfg.remove("vision");
        save(account, cfg);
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
        JsonNode vis = cfg.get("vision");
        String visionKey = "";
        String visionBase = "";
        String visionModel = "";
        if (vis instanceof ObjectNode visObj) {
            visionKey = visObj.path("api_key").asText("");
            visionBase = visObj.path("base_url").asText("");
            visionModel = visObj.path("model").asText("");
            visObj.put("api_key", SecretCipher.mask(visionKey));
        }
        Map<String, Object> m = new HashMap<>();
        m.put("account", account == null ? "" : account);
        m.put("config", cfg);
        m.put("aiConfigured", !plain.isBlank());
        m.put("aiKeyMasked", SecretCipher.mask(plain));
        m.put("visionConfigured", !visionKey.isBlank() && !visionBase.isBlank() && !visionModel.isBlank());
        m.put("visionBaseUrl", visionBase);
        m.put("visionModel", visionModel);
        m.put("visionKeyMasked", SecretCipher.mask(visionKey));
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
            boolean changed = false;
            JsonNode ai = copy.get("ai");
            if (ai instanceof ObjectNode aiObj) {
                String plain = aiObj.path("api_key").asText("");
                if (!plain.isEmpty()) {
                    aiObj.put("api_key", cipher.encrypt(plain));
                    changed = true;
                }
            }
            JsonNode vis = copy.get("vision");
            if (vis instanceof ObjectNode visObj) {
                String plain = visObj.path("api_key").asText("");
                if (!plain.isEmpty()) {
                    visObj.put("api_key", cipher.encrypt(plain));
                    changed = true;
                }
            }
            if (!changed) return;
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
                // 旧脏数据里的非法值也一并清理（不阻断启动；新写入由 validateForUse 严格拒绝）
                JsonNode advNode = obj.get("adv");
                if (advNode instanceof ObjectNode advObj) {
                    java.util.List<String> badKeys = new java.util.ArrayList<>();
                    advObj.fields().forEachRemaining(e -> {
                        try { SettingsSchema.normalizeValue(e.getKey(), e.getValue()); }
                        catch (Exception ex) { badKeys.add(e.getKey()); }
                    });
                    for (String bk : badKeys) advObj.remove(bk);
                }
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
