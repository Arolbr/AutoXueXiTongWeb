package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 安全评估报告 I-01 回归：系统设置白名单、类型与换行校验。 */
class SettingsValidationTest {

    @Test
    void rejectsUnknownKeysAndNewlineInjectionAndNormalizesValues() {
        SettingsService s = new SettingsService(mock(JdbcTemplate.class));
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("chrome_path", "cmd.exe /c whoami");
        assertThrows(ResponseStatusException.class, () -> s.validateAdminUpdate(bad));

        Map<String, String> nl = new LinkedHashMap<>();
        nl.put("auto_retry_delay", "20\n[ai]\napi_key=INJECT");
        assertThrows(ResponseStatusException.class, () -> s.validateAdminUpdate(nl));

        Map<String, String> badNum = new LinkedHashMap<>();
        badNum.put("pool_size", "abc");
        assertThrows(ResponseStatusException.class, () -> s.validateAdminUpdate(badNum));

        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("pool_size", " 3 ");
        ok.put("redeem_system_enabled", "true");
        ok.put("auto_retry_delay", "20");
        Map<String, String> out = s.validateAdminUpdate(ok);
        assertEquals("3", out.get("pool_size"));
        assertEquals("1", out.get("redeem_system_enabled"));
        assertEquals("20", out.get("auto_retry_delay"));
    }
}
