package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.web.ws.AdminSocket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** 真实系统健康采集 + 管理端 WebSocket 实时推送（不写数据库、不伪造数据）。 */
@Service
public class HealthService {
    private final JdbcTemplate jdbc;
    private final TaskService taskService;
    private final WsMetrics wsMetrics;
    private final StringRedisTemplate redis;
    private final AdminSocket adminSocket;
    private final ObjectMapper json = new ObjectMapper();
    private volatile Map<String, Object> lastSnapshot;

    public HealthService(JdbcTemplate jdbc, TaskService taskService, WsMetrics wsMetrics,
                         StringRedisTemplate redis, AdminSocket adminSocket) {
        this.jdbc = jdbc;
        this.taskService = taskService;
        this.wsMetrics = wsMetrics;
        this.redis = redis;
        this.adminSocket = adminSocket;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timestamp", System.currentTimeMillis());
        RuntimeMXBean rt = ManagementFactory.getRuntimeMXBean();
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long heapUsed = mem.getHeapMemoryUsage().getUsed();
        long heapMax = mem.getHeapMemoryUsage().getMax();
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("uptimeSeconds", rt.getUptime() / 1000);
        jvm.put("processors", Runtime.getRuntime().availableProcessors());
        jvm.put("heapUsedMb", heapUsed / 1024 / 1024);
        jvm.put("heapMaxMb", heapMax <= 0 ? -1 : heapMax / 1024 / 1024);
        jvm.put("heapUsedPercent", heapMax <= 0 ? -1 : Math.round(heapUsed * 1000.0 / heapMax) / 10.0);
        jvm.put("threadCount", threads.getThreadCount());
        jvm.put("peakThreadCount", threads.getPeakThreadCount());
        double load = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        jvm.put("systemLoadAverage", load < 0 ? null : Math.round(load * 100) / 100.0);
        Map<String, Object> os = new LinkedHashMap<>();
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean sun) {
                double cpu = sun.getCpuLoad();
                os.put("cpuLoadPercent", cpu < 0 ? null : Math.round(cpu * 1000) / 10.0);
                long total = sun.getTotalMemorySize();
                long free = sun.getFreeMemorySize();
                os.put("memoryTotalMb", total / 1024 / 1024);
                os.put("memoryFreeMb", free / 1024 / 1024);
                os.put("memoryUsedPercent", total <= 0 ? null : Math.round((total - free) * 1000.0 / total) / 10.0);
            }
        } catch (Throwable ignored) {
        }
        File root = new File(".").getAbsoluteFile();
        long diskTotal = root.getTotalSpace();
        long diskFree = root.getUsableSpace();
        Map<String, Object> disk = new LinkedHashMap<>();
        disk.put("path", root.toPath().normalize().toString());
        disk.put("totalMb", diskTotal / 1024 / 1024);
        disk.put("freeMb", diskFree / 1024 / 1024);
        disk.put("usedPercent", diskTotal <= 0 ? null : Math.round((diskTotal - diskFree) * 1000.0 / diskTotal) / 10.0);
        out.put("jvm", jvm);
        out.put("system", os);
        out.put("disk", disk);

        Map<String, Object> db = new LinkedHashMap<>();
        long started = System.nanoTime();
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            db.put("ok", true);
            db.put("latencyMs", Math.round((System.nanoTime() - started) / 10000.0) / 100.0);
        } catch (Exception e) {
            db.put("ok", false);
            db.put("latencyMs", null);
            db.put("error", "数据库连接异常");
        }
        out.put("database", db);

        // 真实 Redis PING 检测（延迟/异常不缓存、不伪造状态）
        Map<String, Object> redisInfo = new LinkedHashMap<>();
        redisInfo.put("checked", true);
        long rStart = System.nanoTime();
        try {
            String pong = redis.execute((RedisCallback<String>) RedisConnection::ping);
            redisInfo.put("ok", "PONG".equalsIgnoreCase(pong));
            redisInfo.put("latencyMs", Math.round((System.nanoTime() - rStart) / 10000.0) / 100.0);
            if (!"PONG".equalsIgnoreCase(pong)) redisInfo.put("error", "Redis 响应异常");
        } catch (Exception e) {
            redisInfo.put("ok", false);
            redisInfo.put("latencyMs", null);
            redisInfo.put("error", "Redis 连接异常");
        }
        out.put("redis", redisInfo);

        Map<String, Object> tasks = new LinkedHashMap<>();
        try {
            tasks.put("running", taskService.runningCount());
            tasks.put("queuePending", jdbc.queryForObject("SELECT COUNT(*) FROM task WHERE status='PENDING' AND admin_deleted=0", Integer.class));
            Timestamp lastStarted = jdbc.queryForObject("SELECT MAX(started_at) FROM task", Timestamp.class);
            tasks.put("lastStartedAt", lastStarted == null ? null
                    : lastStarted.toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        } catch (Exception e) {
            tasks.put("running", taskService.runningCount());
            tasks.put("queuePending", null);
            tasks.put("lastStartedAt", null);
        }
        out.put("tasks", tasks);

        out.put("websocket", wsMetrics.snapshot());

        int python = 0, chrome = 0;
        try {
            var descendants = ProcessHandle.current().descendants().toList();
            for (ProcessHandle p : descendants) {
                String cmd = p.info().command().orElse("").toLowerCase();
                String line = p.info().commandLine().orElse("").toLowerCase();
                if (cmd.contains("python") || line.contains("bridge.py")) python++;
                if (cmd.contains("chrome") || line.contains("chrome")) chrome++;
            }
        } catch (Exception ignored) {
        }
        Map<String, Object> proc = new LinkedHashMap<>();
        proc.put("pythonChildProcesses", python);
        proc.put("chromeDescendantProcesses", chrome);
        out.put("processes", proc);
        return out;
    }

    /** 管理端 WebSocket 实时推送：只在有管理员 WS 连接时采集并推送，默认每 3 秒一次。 */
    @Scheduled(fixedDelayString = "${superstar.health.push-interval-ms:3000}", initialDelay = 1000)
    public void pushHealth() {
        if (!adminSocket.hasClients()) return;
        try {
            Map<String, Object> snap = snapshot();
            lastSnapshot = snap;
            adminSocket.broadcastRaw(json.writeValueAsString(Map.of("type", "health", "data", snap)));
        } catch (Exception ignored) {
        }
    }

    public Map<String, Object> lastSnapshot() {
        return lastSnapshot;
    }
}
