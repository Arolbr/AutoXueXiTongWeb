package com.superstar.web.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 任务生命周期竞态回归测试：
 * - startIfActive 与 cancel 使用同一把锁，取消后绝不能再启动进程；
 * - 已启动的进程被取消时必须被 killer 结束。
 */
class TaskRuntimeTest {

    @Test
    void cancelledBeforeStartNeverLaunchesProcess() throws Exception {
        AtomicInteger kills = new AtomicInteger();
        TaskRuntime rt = new TaskRuntime(1L, p -> kills.incrementAndGet());
        rt.cancel();
        assertTrue(rt.isCancelled());
        AtomicBoolean started = new AtomicBoolean(false);
        Process p = rt.startIfActive(() -> {
            started.set(true);
            return mock(Process.class);
        });
        assertNull(p);
        assertFalse(started.get(), "取消后不能调用进程启动器");
        assertEquals(0, kills.get());
        assertNull(rt.getProcess());
    }

    @Test
    void startThenCancelKillsRegisteredProcess() throws Exception {
        AtomicInteger kills = new AtomicInteger();
        TaskRuntime rt = new TaskRuntime(2L, p -> kills.incrementAndGet());
        Process proc = mock(Process.class);
        when(proc.isAlive()).thenReturn(true);
        Process got = rt.startIfActive(() -> proc);
        assertSame(proc, got);
        assertEquals(2L, rt.taskId());
        assertSame(proc, rt.getProcess());
        rt.cancel();
        assertTrue(rt.isCancelled());
        assertEquals(1, kills.get(), "已启动的进程必须被结束");
        rt.cancel();   // 重复取消安全，不重复杀
        assertEquals(1, kills.get(), "重复取消应保持幂等");
    }

    @Test
    void starterFailurePropagatesAndLeavesNoProcess() {
        TaskRuntime rt = new TaskRuntime(3L, p -> { });
        assertThrows(IOException.class, () -> rt.startIfActive(() -> {
            throw new IOException("spawn failed");
        }));
        assertNull(rt.getProcess());
        assertFalse(rt.isCancelled());
    }
}
