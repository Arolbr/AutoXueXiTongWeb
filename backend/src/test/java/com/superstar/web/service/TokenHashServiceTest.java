package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TokenHashServiceTest {
    @Test
    void hashIsDeterministicAndNewTokenIsHighEntropyHex() {
        assertEquals(TokenHashService.hash("abc"), TokenHashService.hash("abc"));
        assertEquals(64, TokenHashService.hash("abc").length());
        assertTrue(TokenHashService.looksLikeHash(TokenHashService.hash("abc")));
        String a = TokenHashService.newToken(), b = TokenHashService.newToken();
        assertEquals(64, a.length());
        assertNotEquals(a, b);
        assertFalse(TokenHashService.looksLikeHash("legacy-plain-token"));
    }

    @Test
    void migratesLegacyPlaintextTokensButSkipsExistingHashes() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String already = TokenHashService.hash("already");
        when(jdbc.queryForList(anyString())).thenReturn(List.of(
                Map.of("id", 1L, "token", "legacy-token", "admin_token", "legacy-admin"),
                Map.of("id", 2L, "token", already, "admin_token", "")));
        TokenHashService svc = new TokenHashService(jdbc);
        svc.migrateLegacyPlaintextTokens();
        verify(jdbc).update(eq("UPDATE app_user SET token=?, admin_token=? WHERE id=?"),
                eq(TokenHashService.hash("legacy-token")), eq(TokenHashService.hash("legacy-admin")), eq(1L));
        verify(jdbc, never()).update(contains("WHERE id=?"), any(), eq(2L));
    }
}
