package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Cookie 落库加密回归：新写入是密文、旧明文兼容读取、坏密文不崩、启动迁移只处理明文。 */
class CookieVaultTest {

    @Test
    void sealAndOpenHandleEncryptedLegacyAndCorruptValues() {
        SecretCipher cipher = mock(SecretCipher.class);
        AppUserMapper mapper = mock(AppUserMapper.class);
        when(cipher.encrypt("{\"UID\":\"42\"}")).thenReturn("enc:v1:good");
        when(cipher.decrypt("enc:v1:good")).thenReturn("{\"UID\":\"42\"}");
        when(cipher.decrypt("enc:v1:bad")).thenReturn("");
        CookieVault vault = new CookieVault(cipher, mapper);

        assertEquals("enc:v1:good", vault.seal("{\"UID\":\"42\"}"));
        assertEquals("enc:v1:good", vault.seal("enc:v1:good"), "已加密内容不重复加密");
        assertEquals("", vault.seal(""));
        assertEquals("42", vault.open("enc:v1:good").path("UID").asText());
        assertEquals("7", vault.open("{\"UID\":\"7\"}").path("UID").asText(), "旧明文兼容读取");
        assertTrue(vault.open("enc:v1:bad").isObject());
        assertEquals(0, vault.open("enc:v1:bad").size());
        assertEquals(0, vault.open(null).size());
        assertEquals(0, vault.open("{not-json").size());
    }

    @Test
    void migrateEncryptsOnlyLegacyPlaintextCookies() {
        SecretCipher cipher = mock(SecretCipher.class);
        AppUserMapper mapper = mock(AppUserMapper.class);
        AppUser plain = new AppUser();
        plain.setId(1L);
        plain.setCxCookies("{\"UID\":\"1\"}");
        AppUser encrypted = new AppUser();
        encrypted.setId(2L);
        encrypted.setCxCookies("enc:v1:already");
        when(mapper.selectList(any())).thenReturn(List.of(plain, encrypted));
        when(cipher.encrypt("{\"UID\":\"1\"}")).thenReturn("enc:v1:new");
        CookieVault vault = new CookieVault(cipher, mapper);

        vault.migrateLegacy();

        verify(cipher, times(1)).encrypt("{\"UID\":\"1\"}");
        verify(mapper, times(1)).update(isNull(), any(Wrapper.class));
    }
}
