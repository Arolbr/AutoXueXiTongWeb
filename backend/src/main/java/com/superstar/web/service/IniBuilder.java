package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 结构化配置（JSON）→ config.ini 文本。
 *
 * 前端只提交"开关/下拉"这些字段，ini 由服务端生成：
 * 小白用户不需要知道 ini 长什么样，也不给他改错的机会。
 *
 * 注意：高级设置（cfg.adv["section.key"]）**必须合并进对应 section**，
 * 不能另起一个同名 section —— Python 的 configparser 是 strict 模式，
 * 出现两个 [task] 会直接抛 DuplicateSectionError，任务连启动都启动不了。
 */
@Component
public class IniBuilder {

    // 视觉模型配置来自用户「高级设置」中保存的加密配置，执行任务时回填到 [vision]，不把 Key 写进保存的任务 ini。

    public String build(String username, JsonNode cfg, String cookieFile) {
        JsonNode adv = cfg.path("adv");
        Map<String, LinkedHashMap<String, String>> sections = new LinkedHashMap<>();

        // [account]
        LinkedHashMap<String, String> account = section(sections, "account");
        account.put("username", username == null ? "" : username);
        account.put("password", cfg.path("password").asText(""));
        account.put("captcha_mode", "auto");

        // [course]
        LinkedHashMap<String, String> course = section(sections, "course");
        course.put("course_ids", String.join(",", texts(cfg.path("course_ids"))));
        course.put("max_chapters", "0");
        course.put("chapter_order", "forward");

        // [task] —— do_audio 跟随「文档 / 音频」开关，前端没单独给这一项
        boolean doDoc = bool(cfg, "do_document", true);
        LinkedHashMap<String, String> task = section(sections, "task");
        task.put("do_video", String.valueOf(bool(cfg, "do_video", true)));
        task.put("do_document", String.valueOf(doDoc));
        task.put("do_audio", String.valueOf(bool(cfg, "do_audio", doDoc)));
        task.put("do_quiz", String.valueOf(bool(cfg, "do_quiz", false)));
        task.put("do_homework", String.valueOf(bool(cfg, "do_homework", false)));
        task.put("do_exam", "false");

        // [ai]
        JsonNode ai = cfg.path("ai");
        String key = ai.path("api_key").asText("");
        LinkedHashMap<String, String> aiSec = section(sections, "ai");
        aiSec.put("enabled", String.valueOf(!key.isBlank()));
        aiSec.put("provider", "deepseek");
        aiSec.put("base_url", "https://api.deepseek.com");
        String aiModel = ai.path("model").asText("deepseek-chat").trim();
        if (!"deepseek-chat".equals(aiModel) && !"deepseek-reasoner".equals(aiModel)) aiModel = "deepseek-chat";
        aiSec.put("model", aiModel);
        aiSec.put("api_key", key);
        aiSec.put("accuracy", "0.85");
        aiSec.put("verify_rounds", "2");
        aiSec.put("review_max_rounds", "10");

        // [video]
        LinkedHashMap<String, String> video = section(sections, "video");
        String engineRaw = adv.path("video.engine").asText("auto").trim().toLowerCase(java.util.Locale.ROOT);
        String engine = ("auto".equals(engineRaw) || "api".equals(engineRaw) || "browser".equals(engineRaw)) ? engineRaw : "auto";
        double rate = adv.path("video.playback_rate").asDouble(
                cfg.path("playback_rate").asDouble(2.0));
        if (!Double.isFinite(rate)) rate = 2.0;
        rate = Math.max(0.25, Math.min(8.0, rate));
        if ("api".equalsIgnoreCase(engine)) {
            // 接口模式锁死 1.0x：服务端按真实时间校验进度增量，倍速会被判异常
            rate = 1.0;
        }
        video.put("engine", engine);
        video.put("concurrency", String.valueOf(Math.max(1, Math.min(6,
                adv.path("video.concurrency").asInt(3)))));
        video.put("playback_rate", String.valueOf(rate));
        video.put("headless", "true");

        // [runtime]
        LinkedHashMap<String, String> runtime = section(sections, "runtime");
        runtime.put("parallel", String.valueOf(bool(cfg, "parallel", true)));
        runtime.put("dry_run", "false");
        runtime.put("color", "false");

        // [storage]
        LinkedHashMap<String, String> storage = section(sections, "storage");
        if (cookieFile != null && !cookieFile.isBlank()) {
            storage.put("cookie_file", cookieFile.replace("\\", "/"));
        }

        // 高级设置合并：同名键覆盖默认值，未出现过的 section 追加到末尾
        if (adv.isObject()) {
            adv.fields().forEachRemaining(e -> {
                String k = e.getKey();
                // 白名单：只有高级设置里声明过的键才能进 ini。
                // 没有这一条，adv 就能往任意 section 注入任意配置（包括 ai.api_key）。
                if (!SettingsSchema.ALLOWED_KEYS.contains(k)) return;
                int dot = k.indexOf('.');
                if (dot <= 0) return;
                String sec = k.substring(0, dot);
                String name = k.substring(dot + 1);
                section(sections, sec).put(name, e.getValue().asText());
            });
        }

        // 高级设置合并完可能又把 rate 改回去了：接口模式必须最后再锁一次 1.0x
        if ("api".equalsIgnoreCase(video.getOrDefault("engine", ""))) {
            video.put("playback_rate", "1.0");
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, LinkedHashMap<String, String>> e : sections.entrySet()) {
            String secName = e.getKey();
            String secValue = e.getValue().get("username");
            String cookieValue = e.getValue().get("cookie_file");
            for (String s : java.util.List.of(secName, secValue == null ? "" : secValue, cookieValue == null ? "" : cookieValue)) {
                if (!s.chars().allMatch(c -> c >= 0x20 && c != 0x7f)) {
                    throw new IllegalArgumentException("配置包含非法控制字符");
                }
            }
            if (!secName.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("配置节名不合法");
            sb.append('[').append(secName).append("]\n");
            for (Map.Entry<String, String> kv : e.getValue().entrySet()) {
                if (!kv.getKey().matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("配置键名不合法");
                String val = kv.getValue() == null ? "" : kv.getValue();
                if (!val.chars().allMatch(c -> c >= 0x20 && c != 0x7f)) {
                    throw new IllegalArgumentException("配置值包含非法字符");
                }
                sb.append(kv.getKey()).append(" = ").append(kv.getValue()).append('\n');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static LinkedHashMap<String, String> section(
            Map<String, LinkedHashMap<String, String>> sections, String name) {
        return sections.computeIfAbsent(name, k -> new LinkedHashMap<>());
    }

    // ---------------------------------------------------------------- 段落改写 ----
    private static final java.util.regex.Pattern AI_SECTION =
            java.util.regex.Pattern.compile("(?ms)^\\[ai]\\s*$.*?(?=^\\[|\\z)");

    private static final java.util.regex.Pattern TASK_SECTION =
            java.util.regex.Pattern.compile("(?ms)^\\[task]\\s*$.*?(?=^\\[|\\z)");
    private static final java.util.regex.Pattern VISION_SECTION =
            java.util.regex.Pattern.compile("(?ms)^\\[vision]\\s*$.*?(?=^\\[|\\z)");

    /**
     * 执行前注入服务端视觉模型配置（OpenAI 兼容 /chat/completions 视觉接口）。
     * 未配置时原样返回，Python 端会跳过图片题而不是让文本模型猜图。
     */
    public String injectVision(String ini, String baseUrl, String model, String apiKey) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        String m = model == null ? "" : model.trim();
        String key = apiKey == null ? "" : apiKey.trim();
        if (base.isEmpty() || m.isEmpty() || key.isEmpty()) return ini;
        for (String v : java.util.List.of(base, m, key)) {
            if (!v.chars().allMatch(c -> c >= 0x20 && c != 0x7f)) throw new IllegalArgumentException("视觉模型配置包含非法控制字符");
        }
        String out = setSectionValue(ini == null ? "" : ini, VISION_SECTION, "base_url", base);
        out = setSectionValue(out, VISION_SECTION, "model", m);
        out = setSectionValue(out, VISION_SECTION, "api_key", key);
        return out;
    }

    /** 落库前抹掉 Key：库里只留 `api_key =`，跑任务时再回填（见 injectAiKey）。 */
    public String stripApiKey(String ini) {
        return setAiValue(ini, "api_key", "");
    }

    /** 跑任务前把当前账号的 Key 填回 ini；空 Key 顺带把 enabled 关掉。 */
    public String injectAiKey(String ini, String apiKey) {
        String k = apiKey == null ? "" : apiKey;
        String out = setAiValue(ini, "api_key", k);
        return setAiValue(out, "enabled", String.valueOf(!k.isBlank()));
    }

    /** 只改 [ai] 段里的某一项，其它行原样保留。 */
    private static String setAiValue(String ini, String name, String value) {
        return setSectionValue(ini, AI_SECTION, name, value);
    }

    private static String setTaskValue(String ini, String name, String value) {
        return setSectionValue(ini, TASK_SECTION, name, value);
    }

    private static String setSectionValue(String ini, java.util.regex.Pattern section,
                                          String name, String value) {
        if (ini == null) ini = "";
        String rendered = value.isEmpty() ? name + " =" : name + " = " + value;
        java.util.regex.Matcher m = section.matcher(ini);
        if (!m.find()) {
            if (value.isEmpty()) return ini;
            String lead = (ini.isEmpty() || ini.endsWith("\n")) ? "" : "\n";
            String secName = section == TASK_SECTION ? "task" : (section == VISION_SECTION ? "vision" : "ai");
            return ini + lead + "[?]\n".replace("?", secName)
                    + rendered + "\n";
        }
        String block = m.group();
        String line = java.util.regex.Matcher.quoteReplacement(rendered);
        String replaced = block.replaceAll("(?m)^" + java.util.regex.Pattern.quote(name) + " =.*$", line);
        if (!replaced.contains(name + " =")) {
            int nl = replaced.indexOf('\n');
            replaced = nl >= 0
                    ? replaced.substring(0, nl + 1) + rendered + "\n" + replaced.substring(nl + 1)
                    : replaced + "\n" + rendered + "\n";
        }
        return ini.substring(0, m.start()) + replaced + ini.substring(m.end());
    }

    /**
     * 按管理员的板块封禁，把 ini 里的 do_x 关掉。
     * 放在「开跑前」统一处理，续跑 / 自动重试 / 旧配置快照都会遵守最新封禁。
     */
    public String applyBans(String ini, String banFlags) {
        if (ini == null || ini.isBlank()) return ini;
        java.util.Set<String> banned = new java.util.HashSet<>();
        if (banFlags != null) {
            for (String s : banFlags.split(",")) {
                String v = s.trim();
                if (!v.isEmpty()) banned.add(v);
            }
        }
        String out = ini;
        if (banned.contains("video")) out = setTaskValue(out, "do_video", "false");
        if (banned.contains("document")) {
            out = setTaskValue(out, "do_document", "false");
            out = setTaskValue(out, "do_audio", "false");
        }
        if (banned.contains("quiz")) out = setTaskValue(out, "do_quiz", "false");
        if (banned.contains("homework")) out = setTaskValue(out, "do_homework", "false");
        return out;
    }

    private static boolean bool(JsonNode cfg, String field, boolean def) {
        JsonNode n = cfg.path(field);
        return n.isMissingNode() ? def : n.asBoolean(def);
    }

    private static java.util.List<String> texts(JsonNode arr) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (arr.isArray()) {
            arr.forEach(n -> out.add(n.asText()));
        }
        return out;
    }
}
