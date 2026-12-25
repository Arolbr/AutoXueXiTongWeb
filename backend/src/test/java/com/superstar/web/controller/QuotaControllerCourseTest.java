package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.mapper.AppUserMapper;
import com.superstar.web.service.CourseService;
import com.superstar.web.service.QuotaService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 指定课程额度：必须先选绑定用户，课程只能来自该用户的学习通课程列表，后端不信任前端手填。 */
class QuotaControllerCourseTest {

    private QuotaService quota = mock(QuotaService.class);
    private CourseService courses = mock(CourseService.class);
    private AppUserMapper userMapper = mock(AppUserMapper.class);
    private HttpServletRequest req = mock(HttpServletRequest.class);
    private QuotaController controller = new QuotaController(quota, courses, userMapper);

    private AppUser user(long id, String account, boolean admin) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setCxUsername(account);
        u.setIsAdmin(admin ? 1 : 0);
        return u;
    }

    private Map<String, Object> body(Object userId, String targetId, String targetLabel) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("name", "英语卡");
        b.put("cardType", "COURSE");
        b.put("quotaAmount", 1);
        b.put("count", 1);
        b.put("targetId", targetId);
        b.put("targetLabel", targetLabel);
        if (userId != null) b.put("userId", userId);
        return b;
    }

    @Test
    void courseMustBelongToBoundUsersCourseListAndTitleIsServerAuthoritative() throws Exception {
        when(req.getAttribute("appUser")).thenReturn(user(1, "admin", true));
        when(req.getAttribute("authType")).thenReturn("admin");
        when(quota.isCardSystemEnabled()).thenReturn(true);
        AppUser target = user(5, "stu", false);
        when(userMapper.selectById(5L)).thenReturn(target);
        when(courses.list(target)).thenReturn(List.of(
                Map.of("key", "course:eng:1", "title", "大学英语"),
                Map.of("key", "course:math:2", "title", "高等数学")));
        when(quota.createBatch(eq(1L), anyMap())).thenReturn(Map.of("ok", true));
        Map<String, Object> b = body(5, "course:eng:1", "前端伪造的名称");
        assertTrue((Boolean) controller.createBatch(b, req).get("ok"));
        verify(courses).list(target);
        verify(quota).createBatch(eq(1L), argThat((Map<String, Object> m) ->
                "大学英语".equals(m.get("targetLabel")) && "course:eng:1".equals(m.get("targetId"))
                        && Long.valueOf(5L).equals(((Number) m.get("userId")).longValue())));
    }

    @Test
    void rejectsMissingUserMissingTargetAndCourseNotInUsersList() throws Exception {
        when(req.getAttribute("appUser")).thenReturn(user(1, "admin", true));
        when(req.getAttribute("authType")).thenReturn("admin");
        when(quota.isCardSystemEnabled()).thenReturn(true);
        AppUser target = user(5, "stu", false);
        when(userMapper.selectById(5L)).thenReturn(target);
        when(courses.list(target)).thenReturn(List.of(Map.of("key", "course:eng:1", "title", "大学英语")));

        ResponseStatusException noUser = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(null, "course:eng:1", ""), req));
        assertEquals(400, noUser.getStatusCode().value());

        ResponseStatusException allUsers = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(0, "course:eng:1", "大学英语"), req));
        assertEquals(400, allUsers.getStatusCode().value());
        assertTrue(String.valueOf(allUsers.getReason()).contains("不能选择全部用户"));

        ResponseStatusException noTarget = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(5, "", ""), req));
        assertEquals(400, noTarget.getStatusCode().value());

        ResponseStatusException notOwned = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(5, "course:other:99", "别的课"), req));
        assertEquals(400, notOwned.getStatusCode().value());
        assertTrue(String.valueOf(notOwned.getReason()).contains("不在绑定用户"));
        verify(quota, never()).createBatch(anyLong(), anyMap());
    }

    @Test
    void courseListReadFailureBlocksIssuanceAndSwitchOffWins() throws Exception {
        when(req.getAttribute("appUser")).thenReturn(user(1, "admin", true));
        when(req.getAttribute("authType")).thenReturn("admin");
        when(quota.isCardSystemEnabled()).thenReturn(true);
        AppUser target = user(5, "stu", false);
        when(userMapper.selectById(5L)).thenReturn(target);
        when(courses.list(target)).thenThrow(new RuntimeException("cookie expired"));
        ResponseStatusException readFail = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(5, "course:eng:1", "大学英语"), req));
        assertEquals(400, readFail.getStatusCode().value());
        assertTrue(String.valueOf(readFail.getReason()).contains("课程列表失败"));
        verify(quota, never()).createBatch(anyLong(), anyMap());

        when(quota.isCardSystemEnabled()).thenReturn(false);
        ResponseStatusException off = assertThrows(ResponseStatusException.class,
                () -> controller.createBatch(body(5, "course:eng:1", "大学英语"), req));
        assertEquals(403, off.getStatusCode().value());
        verify(courses, times(1)).list(target);   // 开关关闭时不会再读取一次课程
    }
}
