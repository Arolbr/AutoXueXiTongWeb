package com.superstar.web.config;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProductionSecurityGuardTest {
    private static final String STRONG_KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String STRONG_DB_PASSWORD = "A9f3!kQ2#zX8mN4pL7wR";

    @Test
    void devModeWithoutExternalKeyStillStarts() {
        assertDoesNotThrow(() -> ProductionSecurityGuard.validate("", "", false, "", "", ""));
    }

    @Test
    void prodProfileRequiresExternalKeyFlag() {
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", false, STRONG_KEY, "superstar", STRONG_DB_PASSWORD));
    }

    @Test
    void productionRequiresNonBlankValidExternalKey() {
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, "", "superstar", STRONG_DB_PASSWORD));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, "not-base64!!!", "superstar", STRONG_DB_PASSWORD));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true,
                        Base64.getEncoder().encodeToString(new byte[16]), "superstar", STRONG_DB_PASSWORD));
    }

    @Test
    void productionRejectsRootOrWeakDatabaseCredentials() {
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY, "", STRONG_DB_PASSWORD));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY, "superstar", ""));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY, "root", STRONG_DB_PASSWORD));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY, "superstar", "superstar"));
        assertThrows(IllegalStateException.class, () ->
                ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY, "superstar", "short123"));
    }

    @Test
    void productionWithStrongExternalConfigPasses() {
        assertDoesNotThrow(() -> ProductionSecurityGuard.validate("prod", "", true, STRONG_KEY,
                "superstar_app", STRONG_DB_PASSWORD));
        assertDoesNotThrow(() -> ProductionSecurityGuard.validate("", "production", false, STRONG_KEY,
                "superstar_app", STRONG_DB_PASSWORD));
    }
}
