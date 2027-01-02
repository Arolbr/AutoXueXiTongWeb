package com.superstar.web.config;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.TokenHashService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 安全评估报告 L-01/L-04 回归：路径规范化鉴权、矩阵参数拒绝、版本接口不再匿名。 */
class AuthPathSecurityTest {

    private HttpServletResponse resp() throws Exception {
        HttpServletResponse resp = mock(HttpServletResponse.class);
        StringWriter sw = new StringWriter();
        when(resp.getWriter()).thenReturn(new PrintWriter(sw));
        return resp;
    }

    private AppUser admin(boolean admin) {
        AppUser u = new AppUser();
        u.setId(1L); u.setIsAdmin(admin ? 1 : 0); u.setBanned(0);
        u.setTokenExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        u.setAdminTokenExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        return u;
    }

    @Test
    void rejectsMatrixAndEncodedSeparatorsAndBlocksUserTokenOnEncodedAdminPath() throws Exception {
        AppUserMapper mapper = mock(AppUserMapper.class);
        TokenHashService hashes = new TokenHashService(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        AuthInterceptor i = new AuthInterceptor(mapper, hashes);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = resp();
        when(req.getRequestURI()).thenReturn("/api/admin;x/users");
        assertFalse(i.preHandle(req, resp, new Object()));
        verify(resp).setStatus(400);
        verifyNoInteractions(mapper);

        // 管理员账号的 user 态令牌打编码后的 admin 路径也必须 403
        when(req.getRequestURI()).thenReturn("/api/%61dmin/users");
        when(req.getHeader("X-Token")).thenReturn("user-token");
        when(req.getContextPath()).thenReturn("");
        when(mapper.selectOne(any())).thenReturn(admin(true));
        HttpServletResponse resp2 = resp();
        assertFalse(i.preHandle(req, resp2, new Object()));
        verify(resp2).setStatus(403);
    }

    @Test
    void versionRequiresTokenAndUnauthenticatedIs401() throws Exception {
        AppUserMapper mapper = mock(AppUserMapper.class);
        TokenHashService hashes = new TokenHashService(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        AuthInterceptor i = new AuthInterceptor(mapper, hashes);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = resp();
        when(req.getRequestURI()).thenReturn("/api/version");
        when(req.getHeader("X-Token")).thenReturn(null);
        assertFalse(i.preHandle(req, resp, new Object()));
        verify(resp).setStatus(401);
    }

    @Test
    void adminTokenAllowedAdminAndTicketButNotUserApi() throws Exception {
        AppUserMapper mapper = mock(AppUserMapper.class);
        TokenHashService hashes = new TokenHashService(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        AuthInterceptor i = new AuthInterceptor(mapper, hashes);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRequestURI()).thenReturn("/api/tasks");
        when(req.getHeader("X-Token")).thenReturn("admin-token");
        when(req.getContextPath()).thenReturn("");
        AppUser a = admin(true);
        when(mapper.selectOne(any())).thenReturn(null, a);
        HttpServletResponse resp = resp();
        assertFalse(i.preHandle(req, resp, new Object()));
        verify(resp).setStatus(403);
    }

    @Test
    void expiredOrUndatedTokenIsRejectedWith401() throws Exception {
        AppUserMapper mapper = mock(AppUserMapper.class);
        TokenHashService hashes = new TokenHashService(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        AuthInterceptor i = new AuthInterceptor(mapper, hashes);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRequestURI()).thenReturn("/api/tasks");
        when(req.getHeader("X-Token")).thenReturn("old-token");
        when(req.getContextPath()).thenReturn("");
        AppUser expired = admin(false);
        expired.setTokenExpiresAt(java.time.LocalDateTime.now().minusMinutes(1));
        when(mapper.selectOne(any())).thenReturn(expired, (AppUser) null);
        HttpServletResponse resp = resp();
        assertFalse(i.preHandle(req, resp, new Object()));
        verify(resp).setStatus(401);

        AppUser undated = admin(false);
        undated.setTokenExpiresAt(null);
        when(mapper.selectOne(any())).thenReturn(undated, (AppUser) null);
        HttpServletResponse resp2 = resp();
        assertFalse(i.preHandle(req, resp2, new Object()));
        verify(resp2).setStatus(401);
    }
}
