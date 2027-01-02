package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.mapper.AppConfigMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 安全评估报告 M-01 回归：配置值注入/非法键/控制字符/越界值必须被拒绝。 */
class ConfigSecurityTest {

    private ConfigService svc() {
        return new ConfigService(mock(AppConfigMapper.class), mock(SecretCipher.class));
    }

    private ObjectNode obj(String json) throws Exception {
        return (ObjectNode) new ObjectMapper().readTree(json);
    }

    @Test
    void rejectsInjectionInEngineValueAndUnknownSections() throws Exception {
        ConfigService s = svc();
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(obj("{\"do_exam\":true}")));
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(obj("{\"unknown\":1}")));
        ObjectNode bad = obj("{\"adv\":{\"video.engine\":\"browser\\nchrome_path = C:/tmp/evil.exe\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(bad));
        ObjectNode unknown = obj("{\"adv\":{\"vision.base_url\":\"http://127.0.0.1:9\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(unknown));
        ObjectNode proxy = obj("{\"adv\":{\"network.proxy\":\"http://127.0.0.1:7890\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(proxy));
        ObjectNode badNumber = obj("{\"adv\":{\"video.concurrency\":1.9}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badNumber));
        ObjectNode badEngine = obj("{\"adv\":{\"video.engine\":\"browser;calc\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badEngine));
    }

    @Test
    void rejectsCourseIdAndBooleanNewlineInjection() throws Exception {
        ConfigService s = svc();
        ObjectNode badIds = obj("{\"course_ids\":[\"244776863:152240041\\n[task]\\ndo_exam = true\"]}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badIds));
        ObjectNode badBool = obj("{\"do_video\":\"true\\n[vision]\\nbase_url=http://evil\"}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badBool));
        ObjectNode badModel = obj("{\"ai\":{\"model\":\"deepseek-chat\\n[vision]\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badModel));
        ObjectNode badBase = obj("{\"ai\":{\"base_url\":\"http://169.254.169.254\"}}");
        assertThrows(ResponseStatusException.class, () -> s.validateForUse(badBase));
    }

    @Test
    void acceptsAndNormalizesLegitimateAdvancedSettings() throws Exception {
        ConfigService s = svc();
        ObjectNode ok = obj("{\"do_video\":true,\"course_ids\":[\"244776863:152240041\"],"
                + "\"adv\":{\"video.engine\":\"auto\",\"video.concurrency\":\"3\",\"video.playback_rate\":2,"
                + "\"ai.accuracy\":0.85,\"network.timeout\":30,\"ui.background\":\"none\"},\"ai\":{\"model\":\"deepseek-chat\"}}");
        s.validateForUse(ok);
        assertEquals("auto", ok.path("adv").path("video.engine").asText());
        assertEquals(3, ok.path("adv").path("video.concurrency").asInt());
        assertEquals(2.0, ok.path("adv").path("video.playback_rate").asDouble(), 0.001);
        assertEquals((ObjectNode.class), ok.get("adv").getClass());
    }

    @Test
    void iniBuilderRefusesControlCharactersAsDefenseInDepth() throws Exception {
        IniBuilder b = new IniBuilder();
        ObjectNode cfg = obj("{\"password\":\"p\\n[vision]\\nbase_url=http://127.0.0.1\",\"adv\":{}}");
        assertThrows(IllegalArgumentException.class, () -> b.build("user", cfg, ""));
    }
}
