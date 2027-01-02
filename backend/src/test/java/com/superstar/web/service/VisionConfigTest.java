package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.mapper.AppConfigMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 用户高级设置里的识图 AI 配置：执行前注入、Key 不落入快照、SSRF 地址校验。 */
class VisionConfigTest {
    @Test
    void injectsVisionSectionOnlyWhenConfiguredAndRejectsControlChars() {
        IniBuilder b = new IniBuilder();
        String baseIni = "[ai]\nenabled = false\napi_key =\n";
        assertEquals(baseIni, b.injectVision(baseIni, "", "", ""), "未配置视觉模型时保持原样，图片题会被安全跳过");

        String out = b.injectVision(baseIni, "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max", "sk-vision-test");
        assertTrue(out.contains("[vision]\n"), out);
        assertTrue(out.contains("base_url = https://dashscope.aliyuncs.com/compatible-mode/v1\n"), out);
        assertTrue(out.contains("model = qwen-vl-max\n"), out);
        assertTrue(out.contains("api_key = sk-vision-test\n"), out);
        assertThrows(IllegalArgumentException.class,
                () -> b.injectVision(baseIni, "https://example.com/v1", "m", "sk-test\n[task]\ndo_exam = true"));
    }

    @Test
    void validatesUserVisionConfigAndBlocksPrivateUrl() throws Exception {
        // 本测试环境 DNS 会把外网域名解析为 198.18.x（非公网），因此用与生产一致的白名单入口验证合法模型域名；
        // 对 IP 字面量和绕过写法仍走真实解析校验。
        ConfigService s = new ConfigService(mock(AppConfigMapper.class), mock(SecretCipher.class),
                "dashscope.aliyuncs.com");
        ObjectMapper om = new ObjectMapper();
        ObjectNode ok = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"https://dashscope.aliyuncs.com/compatible-mode/v1\",\"model\":\"qwen-vl-max\",\"api_key\":\"sk-test\"}}");
        s.validateForUse(ok);
        ObjectNode local = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"http://127.0.0.1:11434/v1\",\"model\":\"llava\",\"api_key\":\"k\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(local));
        ObjectNode meta = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"http://169.254.169.254/latest\",\"model\":\"m\",\"api_key\":\"k\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(meta));
        for (String badUrl : new String[]{
                "http://2130706433:18889/v1", "http://0x7f000001:18889/v1",
                "http://localhost.:18889/v1", "http://127.0.0.1.nip.io:18889/v1",
                "http://[::ffff:127.0.0.1]:18889/v1"}) {
            ObjectNode bypass = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"" + badUrl
                    + "\",\"model\":\"m\",\"api_key\":\"k\"}}");
            assertThrows(ResponseStatusException.class, () -> s.validateForUse(bypass), badUrl);
        }
        ObjectNode extra = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"https://example.com/v1\",\"model\":\"m\",\"api_key\":\"k\",\"evil\":\"x\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(extra));
        ObjectNode bad = (ObjectNode) om.readTree("{\"vision\":{\"base_url\":\"https://example.com/v1\",\"model\":\"m\\n[ai]\",\"api_key\":\"k\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(bad));
    }
}
