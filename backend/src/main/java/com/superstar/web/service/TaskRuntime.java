package com.superstar.web.service;

import java.util.function.Consumer;

/**
 * 单个任务的执行生命周期控制对象（替换原先散落在 TaskService 里的“先查库再启动”竞态写法）。
 *
 * 关键约束：检查 cancelled、启动 Python 进程、登记 process 必须在同一把锁里完成。
 * cancel() 也使用同一把锁：要么在启动前看到 cancelled=true 从而根本不启动；
 * 要么等进程登记完成后立刻杀掉它。不存在“刚检查完就被停止，然后又偷偷启动”的窗口。
 */
final class TaskRuntime {

    @FunctionalInterface
    interface ProcessStarter {
        Process start() throws Exception;
    }

    private final long taskId;
    private final Consumer<Process> killer;
    private boolean cancelled;
    private Process process;

    TaskRuntime(long taskId, Consumer<Process> killer) {
        this.taskId = taskId;
        this.killer = killer;
    }

    long taskId() {
        return taskId;
    }

    synchronized boolean isCancelled() {
        return cancelled;
    }

    synchronized Process getProcess() {
        return process;
    }

    /**
     * 只有尚未取消才真正调用 starter.start() 并登记进程；若已被取消直接返回 null。
     * 持有本对象锁期间 cancel() 无法返回，因此不会漏杀刚启动的进程。
     */
    Process startIfActive(ProcessStarter starter) throws Exception {
        synchronized (this) {
            if (cancelled) return null;
            Process p = starter.start();
            process = p;
            return p;
        }
    }

    /** 标记取消并结束已经登记的进程；重复调用安全。 */
    void cancel() {
        Process p;
        synchronized (this) {
            if (cancelled) return;
            cancelled = true;
            p = process;
        }
        if (p != null && p.isAlive()) {
            try {
                killer.accept(p);
            } catch (Exception ignored) {
            }
        }
    }
}
