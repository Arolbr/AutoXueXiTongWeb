package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 主密钥落库回归：加密密文存 app_config，主密钥存 sys_secret，
 * 换一个进程（不再依赖 data/secret.key）仍能解开旧密文。
 */
class SecretCipherTest {

    private JdbcTemplate fakeJdbc(Map<String, String> kv) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), any())).thenAnswer((InvocationOnMock inv) -> {
            return kv.isEmpty() ? new ArrayList<String>() : new ArrayList<>(kv.values());
        });
        doAnswer((InvocationOnMock inv) -> {
            List<Object> flat = new ArrayList<>();
            for (Object a : inv.getArguments()) {
                if (a instanceof Object[] arr) flat.addAll(Arrays.asList(arr));
                else flat.add(a);
            }
            if (flat.size() >= 3) kv.putIfAbsent(String.valueOf(flat.get(1)), String.valueOf(flat.get(2)));
            return 1;
        }).when(jdbc).update(anyString(), any(Object[].class));
        return jdbc;
    }

    @Test
    void masterKeyStoredInDbAndCiphertextSurvivesNewProcess() {
        Map<String, String> kv = new HashMap<>();
        JdbcTemplate jdbc = fakeJdbc(kv);

        SecretCipher first = new SecretCipher("", jdbc);
        String cipher = first.encrypt("sk-persist-1234567890");
        assertTrue(SecretCipher.isEncrypted(cipher));
        assertFalse(cipher.contains("sk-persist"));
        assertEquals(1, kv.size(), "主密钥应写入数据库");

        // 模拟换进程 / 清空 data 后重启：只拿数据库里的主密钥
        SecretCipher second = new SecretCipher("", jdbc);
        assertEquals("sk-persist-1234567890", second.decrypt(cipher));
        assertTrue(second.decryptsWithPrimary(cipher));
    }

    @Test
    void externalConfiguredKeyTakesPrecedenceAndWrongKeyFailsClosed() {
        Map<String, String> kv = new HashMap<>();
        byte[] k1 = new byte[32];
        byte[] k2 = new byte[32];
        Arrays.fill(k1, (byte) 1);
        Arrays.fill(k2, (byte) 2);
        String b1 = java.util.Base64.getEncoder().encodeToString(k1);
        String b2 = java.util.Base64.getEncoder().encodeToString(k2);
        JdbcTemplate jdbc = fakeJdbc(kv);

        SecretCipher withEnv = new SecretCipher(b1, jdbc);
        String cipher = withEnv.encrypt("sk-env-test-abcdef");
        assertEquals("sk-env-test-abcdef", withEnv.decrypt(cipher));

        SecretCipher wrong = new SecretCipher(b2, jdbc);
        assertEquals("", wrong.decrypt(cipher), "错误主密钥不能解出脏字符串");
        assertFalse(wrong.decryptsWithPrimary(cipher));
    }
}
