package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证"落库脱敏 / 执行回填"这对操作是互逆的：
 * 库里不能留明文 Key，但真正跑任务时拿到的 ini 必须带着 Key。
 */
class IniKeyTest {

    private final IniBuilder builder = new IniBuilder();
    private final ObjectMapper json = new ObjectMapper();

    private ObjectNode cfgWithKey(String key) {
        ObjectNode cfg = json.createObjectNode();
        ObjectNode ai = cfg.putObject("ai");
        ai.put("api_key", key);
        ai.put("model", "deepseek-chat");
        return cfg;
    }

    @Test
    void stripRemovesKeyButKeepsEverythingElse() {
        String ini = builder.build("10000000000", cfgWithKey("sk-test-0123456789"), "");
        assertTrue(ini.contains("api_key = sk-test-0123456789"), "构建时应该带上 Key");

        String stored = builder.stripApiKey(ini);
        assertFalse(stored.contains("sk-test-0123456789"), "落库版本不能有明文 Key");
        assertTrue(stored.contains("api_key ="), "[ai] 段仍保留空 api_key 行");
        assertTrue(stored.contains("accuracy = 0.85"), "其它 [ai] 配置不受影响");
        assertTrue(stored.contains("[storage]"), "其它段不受影响");
    }

    @Test
    void injectRestoresKeyAtRuntime() {
        String stored = builder.stripApiKey(builder.build("u", cfgWithKey("sk-test-0123456789"), ""));
        String runtime = builder.injectAiKey(stored, "sk-test-0123456789");
        assertTrue(runtime.contains("api_key = sk-test-0123456789"), "执行前应回填 Key");
        assertTrue(runtime.contains("enabled = true"), "有 Key 时 enabled 打开");
    }

    @Test
    void injectWithEmptyKeyDisablesAi() {
        String stored = builder.stripApiKey(builder.build("u", cfgWithKey("sk-x"), ""));
        String runtime = builder.injectAiKey(stored, "");
        assertTrue(runtime.contains("enabled = false"), "没配 Key 时不启用 AI");
        assertFalse(runtime.contains("api_key = sk-"), "不能残留旧 Key");
    }

    @Test
    void injectAddsSectionWhenMissing() {
        String runtime = builder.injectAiKey("[task]\ndo_quiz = true\n", "sk-new");
        assertTrue(runtime.contains("[ai]"), "缺失 [ai] 段时应补上");
        assertTrue(runtime.contains("api_key = sk-new"));
    }
}
