package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.web.ws.LoginSocket;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 登录结果重放回归：status 第一次返回结果后 close 不能把 remember 的缓存清掉。 */
class LoginServiceReplayTest {

    @Test
    void closePreservesRememberedResultAndMethodUntilCancel() throws Exception {
        LoginService svc = new LoginService(mock(LoginSocket.class));
        ObjectMapper json = new ObjectMapper();
        ObjectNode res = json.createObjectNode().put("ok", true).put("name", "测试用户").put("token", "tok");
        svc.remember("login-1", res, "qr");
        svc.close("login-1");

        assertEquals("qr", svc.methodOf("login-1"), "关闭活会话后仍应知道原登录方式");
        assertTrue(svc.status("login-1").path("ok").asBoolean(), "重放缓存不能被 close 清掉");
        assertEquals("tok", svc.status("login-1").path("token").asText());

        svc.cancel("login-1");
        assertFalse(svc.status("login-1").path("ok").asBoolean(), "主动取消后才清空缓存");
        assertNull(svc.methodOf("login-1"));
    }
}
