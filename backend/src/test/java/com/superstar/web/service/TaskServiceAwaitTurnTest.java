package com.superstar.web.service;

import com.superstar.web.entity.TaskEntity;
import com.superstar.web.mapper.TaskMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 调度资格回归测试：awaitTurn 返回 false 时 runTask 不能继续启动子进程。
 */
class TaskServiceAwaitTurnTest {

    private TaskService serviceWith(TaskMapper mapper, int poolSize) {
        TaskService svc = new TaskService(mapper, null, null, null, null, null, null, null,
                new IniBuilder(), null, mock(org.springframework.transaction.PlatformTransactionManager.class));
        ReflectionTestUtils.setField(svc, "poolSize", poolSize);
        return svc;
    }

    private TaskEntity task(long id, String status) {
        TaskEntity t = new TaskEntity();
        t.setId(id);
        t.setStatus(status);
        t.setPriority(0);
        return t;
    }

    @Test
    void interruptedWhileWaitingReturnsFalseWithoutAdmitting() {
        TaskMapper mapper = mock(TaskMapper.class);
        TaskEntity t = task(1L, "PENDING");
        when(mapper.selectById(1L)).thenReturn(t);
        when(mapper.selectList(any())).thenReturn(List.of(t));
        TaskService svc = serviceWith(mapper, 0); // 没有空槽，必定进入等待

        Thread.currentThread().interrupt();
        try {
            Boolean got = ReflectionTestUtils.invokeMethod(svc, "awaitTurn", 1L);
            assertEquals(Boolean.FALSE, got, "线程被中断时应返回 false");
            assertEquals("PENDING", t.getStatus(), "不能把任务改成 RUNNING");
            assertEquals(0, svc.runningCount(), "不能占用 admitted 并发槽");
        } finally {
            Thread.interrupted(); // 清理测试中断标记
        }
    }

    @Test
    void stoppedOrDeletedTaskReturnsFalse() {
        TaskMapper mapper = mock(TaskMapper.class);
        when(mapper.selectById(2L)).thenReturn(task(2L, "STOPPED"));
        TaskService svc = serviceWith(mapper, 2);
        Boolean got = ReflectionTestUtils.invokeMethod(svc, "awaitTurn", 2L);
        assertEquals(Boolean.FALSE, got);
        assertEquals(0, svc.runningCount());

        when(mapper.selectById(3L)).thenReturn(null);
        assertEquals(Boolean.FALSE, ReflectionTestUtils.<Boolean>invokeMethod(svc, "awaitTurn", 3L));
    }

    @Test
    void pendingTaskWithFreeSlotGetsAdmissionAndRuns() {
        TaskMapper mapper = mock(TaskMapper.class);
        TaskEntity t = task(4L, "PENDING");
        when(mapper.selectById(4L)).thenReturn(t);
        when(mapper.selectList(any())).thenReturn(List.of(t));
        TaskService svc = serviceWith(mapper, 1);
        Boolean got = ReflectionTestUtils.invokeMethod(svc, "awaitTurn", 4L);
        assertEquals(Boolean.TRUE, got);
        assertEquals("RUNNING", t.getStatus());
        assertEquals(1, svc.runningCount());
    }
}
