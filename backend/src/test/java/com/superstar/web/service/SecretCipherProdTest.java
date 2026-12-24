package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class SecretCipherProdTest {
    private static String key(int seed) {
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) b[i] = (byte) (seed + i);
        return Base64.getEncoder().encodeToString(b);
    }

    @Test
    void productionRequiresExternalKeyAndNeverFallsBackToDb() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        assertThrows(IllegalStateException.class, () -> new SecretCipher("", "", true, "", "", jdbc));
        assertThrows(IllegalStateException.class, () -> new SecretCipher("", "", false, "prod", "", jdbc));
        assertThrows(IllegalArgumentException.class, () -> new SecretCipher("not-base64", "", true, "", "", jdbc));
        verifyNoInteractions(jdbc);
    }

    @Test
    void previousKeyCanDecryptOldCiphertextForRotation() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String old = new SecretCipher(key(1), "", false, "", "", jdbc).encrypt("my-secret-cookie");
        SecretCipher rotated = new SecretCipher(key(9), key(1), false, "", "", jdbc);
        assertEquals("my-secret-cookie", rotated.decrypt(old));
        assertFalse(rotated.decryptsWithPrimary(old));
        String fresh = rotated.encrypt("my-secret-cookie");
        assertEquals("my-secret-cookie", rotated.decrypt(fresh));
        assertTrue(rotated.decryptsWithPrimary(fresh));
    }
}
