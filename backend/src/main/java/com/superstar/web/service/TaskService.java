package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.web.entity.TaskEntity;
import com.superstar.web.entity.TaskEvent;
import com.superstar.web.mapper.TaskEventMapper;
import com.superstar.web.mapper.TaskMapper;
import com.superstar.web.ws.TaskSocket;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 任务调度：一个线程 = 一个 Python 子进程，互不影响。
 *
 * 为什么是进程而不是线程：SuperStar 的播放器池 / UI 状态 / 日志配置都是进程级单例，
 * 进程隔离后这些天然不冲突，Python 主核心一行都不用改。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);

    @Value("${superstar.auto-retry-face:2}")
    private int autoRetryFace;
    @Value("${superstar.start-ack-timeout-seconds:30}")
    private int startAckTimeout = 30;
    @Value("${superstar.log-retention.debug-days:5}")
    private int keepDebugDays = 5;
    @Value("${superstar.log-retention.info-days:30}")
    private int keepInfoDays = 30;
    @Value("${superstar.log-retention.error-days:180}")
    private int keepErrorDays = 180;
    /** 人脸自动核验暂停开关；默认 false，不再向任务进程注入人脸视频/照片 */
    @Value("${superstar.face-auto-enabled:false}")
    private boolean faceAutoEnabled;
    @Value("${superstar.auto-retry-delay-seconds:20}")
    private int retryDelay;
    private final ObjectMapper json = new ObjectMapper();

    @Value("${superstar.python}")
    private String python;
    @Value("${superstar.bridge}")
    private String bridge;
    @Value("${superstar.pool-size:2}")
    private volatile int poolSize;
    @Value("${superstar.home:./python-core}")
    private String superstarHome;

    private final TaskMapper taskMapper;
    private final TaskEventMapper eventMapper;
    private final TaskSocket socket;
    private final com.superstar.web.mapper.AppUserMapper userMapperRef;
    private final ConfigService configService;
    private final SettingsService settingsService;
    private final ProgressCache progressCache;
    private final com.superstar.web.ws.UserSocket userSocket;
    private final IniBuilder iniBuilder;
    private final com.superstar.web.ws.AdminSocket admin;
    private final CookieVault cookieVault;
    private final QuotaService quotaService;
    private final org.springframework.transaction.support.TransactionTemplate txTemplate;

    /**
     * 调度状态全部在当前 JVM 内存里（runtimes / schedLock），当前阶段只支持单实例部署；
     * 多实例需要后续引入数据库/Redis 任务租约 + executionId/fencing token。
     *
     * 线程模型：
     *   - 调度线程（单线程）：定时/被唤醒时扫描 PENDING，按优先级抢占空槽并把任务交给执行池；
     *     不再为每个排队任务创建一个睡眠轮询的线程。
     *   - 执行池（有界，最多 20 个线程）：每个 RUNNING 任务一个线程；实际并发数还受 poolSize 限制。
     */
    private static final int MAX_TASK_WORKERS = 20;
    private final ThreadPoolExecutor execPool = new ThreadPoolExecutor(
            1, MAX_TASK_WORKERS, 60L, TimeUnit.SECONDS, new SynchronousQueue<>(),
            r -> {
                Thread t = new Thread(r, "task-exec");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final java.util.concurrent.ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "task-scheduler");
                t.setDaemon(true);
                return t;
            });
    /** 已领取（RUNNING/正在启动）的任务生命周期对象；size 即当前占用的并发槽数量 */
    private final Map<Long, TaskRuntime> runtimes = new ConcurrentHashMap<>();
    /** 串行化「领取 PENDING 任务 -> 落库 RUNNING」与「stop 落库 STOPPED」的竞态窗口 */
    private final Object schedLock = new Object();
    private final Map<Long, Process> running = new ConcurrentHashMap<>();
    private final Map<Long, BufferedWriter> stdins = new ConcurrentHashMap<>();
    /** 本轮出现过 scan（人脸/扫码）事件的任务 */
    private final java.util.Set<Long> scanSeen = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ScheduledExecutorService retryPool =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "auto-retry");
                t.setDaemon(true);
                return t;
            });

    public TaskService(TaskMapper taskMapper, TaskEventMapper eventMapper,
                       TaskSocket socket,
                       com.superstar.web.mapper.AppUserMapper userMapperRef,
                       ConfigService configService, SettingsService settingsService, ProgressCache progressCache, com.superstar.web.ws.UserSocket userSocket, IniBuilder iniBuilder,
                       com.superstar.web.ws.AdminSocket admin,
                       CookieVault cookieVault,
                       QuotaService quotaService,
                       org.springframework.transaction.PlatformTransactionManager txManager) {
        this.taskMapper = taskMapper;
        this.eventMapper = eventMapper;
        this.socket = socket;
        this.userMapperRef = userMapperRef;
        this.configService = configService;
        this.settingsService = settingsService;
        this.progressCache = progressCache;
        this.userSocket = userSocket;
        this.iniBuilder = iniBuilder;
        this.admin = admin;
        this.cookieVault = cookieVault;
        this.quotaService = quotaService;
        this.txTemplate = new org.springframework.transaction.support.TransactionTemplate(txManager);
    }

    public TaskEntity get(Long taskId) {
        return taskMapper.selectById(taskId);
    }


    /** 调 bridge 的 progress 命令，返回该课剩余任务点。 */
    /**
     * 在独立读取线程里消费桥接进程 stdout，主线程只做带截止时间的 poll：
     * readLine() 本身是阻塞的，超时后不能再靠外层 while 判断，否则 Python 不输出时线程会永远卡住。
     */
    private JsonNode waitForBridgeEvent(Process proc, long timeoutMs,
                                        java.util.function.Predicate<String> match) throws Exception {
        java.util.concurrent.BlockingQueue<String> lines = new java.util.concurrent.LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    proc.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = br.readLine()) != null) lines.offer(l);
            } catch (Exception ignored) {
            } finally {
                lines.offer("__EOF__");
            }
        }, "bridge-reader-" + proc.pid());
        reader.setDaemon(true);
        reader.start();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                try { proc.destroyForcibly(); } catch (Exception ignored) { }
                log.warn("桥接进程 {} 响应超时（{}ms），已强制结束", proc.pid(), timeoutMs);
                return null;
            }
            String line = lines.poll(remain, TimeUnit.MILLISECONDS);
            if (line == null) {
                try { proc.destroyForcibly(); } catch (Exception ignored) { }
                log.warn("桥接进程 {} 响应超时（{}ms），已强制结束", proc.pid(), timeoutMs);
                return null;
            }
            if ("__EOF__".equals(line)) return null;
            if (match.test(line)) {
                try {
                    return json.readTree(line);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 检查某用户的 cookie 是否还有效（代开任务前用）。 */
    public boolean checkCookie(com.superstar.web.entity.AppUser user) {
        try {
            java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path f = dir.resolve("cookies-" + user.getId() + ".json");
            var root = json.createObjectNode();
            root.put("_username", user.getCxUsername());
            root.set("cookies", cookieVault.open(user.getCxCookies()));
            java.nio.file.Files.writeString(f, root.toString());

            com.fasterxml.jackson.databind.node.ObjectNode cfg =
                    (com.fasterxml.jackson.databind.node.ObjectNode) configService.get(user.getCxUsername()).deepCopy();
            cfg.set("course_ids", json.createArrayNode());
            String ini = iniBuilder.build(user.getCxUsername(), cfg, "");
            String p0 = f.toAbsolutePath().toString().replace("\\", "/");
            ini = ini.replaceAll("(?m)^cookie_file =.*$", "cookie_file = " + p0);
            if (!ini.contains("cookie_file")) {
                ini = ini.replace("[storage]", "[storage]\ncookie_file = " + p0);
            }

            ProcessBuilder pb = bridgeProcess();
            pb.redirectErrorStream(true);
            pb.environment().put("SUPERSTAR_HOME",
                    java.nio.file.Path.of(superstarHome).toAbsolutePath().toString());
            Process proc = pb.start();
            var w = new BufferedWriter(new java.io.OutputStreamWriter(
                    proc.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
            writeCommand(w, Map.of("cmd", "check", "config", ini));

            try {
                JsonNode node = waitForBridgeEvent(proc, 60_000,
                        line -> line.contains("\"check\"") && line.contains("\"type\""));
                return node != null && node.path("ok").asBoolean(false);
            } finally {
                proc.destroyForcibly();
            }
        } catch (Exception e) {
            log.warn("检查 cookie 失败: {}", e.toString());
        }
        return false;
    }

    public Object progressOf(com.superstar.web.entity.AppUser user, String courseKey, boolean force) {
        if (force) {
            progressCache.evict(user.getId(), courseKey);
        }
        return progressOf(user, courseKey);
    }

    public Object progressOf(com.superstar.web.entity.AppUser user, String courseKey) {
        try {
            String cached = progressCache.get(user.getId(), courseKey);
            if (cached != null && !cached.isBlank()) {
                var node = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(cached);
                node.put("cached", true);
                return node;
            }
        } catch (Exception ignored) {
        }
        try {
            java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path f = dir.resolve("cookies-" + user.getId() + ".json");
            var root = json.createObjectNode();
            root.put("_username", user.getCxUsername());
            root.set("cookies", cookieVault.open(user.getCxCookies()));
            java.nio.file.Files.writeString(f, root.toString());

            com.fasterxml.jackson.databind.node.ObjectNode cfg =
                    (com.fasterxml.jackson.databind.node.ObjectNode) configService.get(user.getCxUsername()).deepCopy();
            cfg.set("course_ids", json.createArrayNode());
            String ini = iniBuilder.build(user.getCxUsername(), cfg, "");
            // 用他自己的 cookie 文件：没有密码也能查（否则 bridge 会尝试密码登录而失败）
            String progressCookiePath = f.toAbsolutePath().toString().replace("\\", "/");
            ini = ini.replaceAll("(?m)^cookie_file =.*$", "cookie_file = " + progressCookiePath);
            if (!ini.contains("cookie_file")) {
                ini = ini.replace("[storage]", "[storage]\ncookie_file = " + progressCookiePath);
            }

            ProcessBuilder pb = bridgeProcess();
            pb.redirectErrorStream(true);
            pb.environment().put("SUPERSTAR_HOME",
                    java.nio.file.Path.of(superstarHome).toAbsolutePath().toString());
            Process proc = pb.start();
            // 注意：不能关 stdin！关了 bridge 主循环就结束，daemon 线程会被杀掉，
            // 进度事件还没发出来进程就退出了。
            var w = new BufferedWriter(new java.io.OutputStreamWriter(
                    proc.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
            writeCommand(w, Map.of("cmd", "progress", "courseKey", courseKey, "config", ini));
            try {
                JsonNode node = waitForBridgeEvent(proc, 60_000,
                        line -> line.contains("\"progress\"") && line.contains("\"type\""));
                if (node != null) {
                    try {
                        // 只缓存成功结果：失败（如 cookie 过期）下次要重新试
                        if (node.path("ok").asBoolean(false)) {
                            progressCache.put(user.getId(), courseKey, node.toString());
                        }
                    } catch (Exception ignored) {
                    }
                    return node;
                }
            } finally {
                proc.destroyForcibly();
            }
        } catch (Exception e) {
            log.warn("取课程进度失败: {}", e.toString());
            return Map.of("ok", false, "error", "读取进度失败: " + e);
        }
        return Map.of("ok", false, "error", "读取进度失败（bridge 无 progress 输出）");
    }

    static final class ChromeProcInfo {
        final long pid;
        final String command;

        ChromeProcInfo(long pid, String command) {
            this.pid = pid;
            this.command = command;
        }
    }

    /**
     * 只扫描本服务 data 目录下、命令行带 --user-data-dir=.../chrome-profile-<taskId>-<ts> 的 Chrome。
     * 返回受管 profile 的规范化路径；不属于本服务的浏览器一律返回 null（绝不碰用户自己的 Chrome）。
     */
    static String managedProfileOf(String command, Path managedDataDir) {
        if (command == null) return null;
        String raw;
        // 兼容三种命令行写法：--user-data-dir=path、--user-data-dir="带 空格/path"、"--user-data-dir=带 空格/path"
        Matcher wholeQuoted = Pattern.compile("\"(--user-data-dir=[^\"]+)\"").matcher(command);
        if (wholeQuoted.find()) {
            raw = wholeQuoted.group(1).substring("--user-data-dir=".length());
        } else {
            Matcher m = Pattern.compile("--user-data-dir=(?:\"([^\"]+)\"|'([^']+)'|([^\\s]+))").matcher(command);
            if (!m.find()) return null;
            raw = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
        }
        if (raw == null || raw.isBlank()) return null;
        try {
            Path profile = Path.of(raw).toAbsolutePath().normalize();
            String profileStr = profile.toString().replace('\\', '/');
            String rootStr = managedDataDir.toString().replace('\\', '/');
            if (isWindows()) {
                if (!profileStr.toLowerCase(Locale.ROOT).startsWith(rootStr.toLowerCase(Locale.ROOT) + "/")) return null;
            } else if (!profile.startsWith(managedDataDir)) {
                return null;
            }
            String base = profile.getFileName().toString();
            // 例：chrome-profile-123-1760000000000  或 多线路的 ...-1
            if (!base.matches("chrome-profile-\\d+-[0-9]+(?:-\\d+)?")) return null;
            return profile.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static Long ownerTaskOf(String profilePath) {
        try {
            String base = Path.of(profilePath).getFileName().toString();
            Matcher m = Pattern.compile("chrome-profile-(\\d+)-").matcher(base);
            return m.find() ? Long.valueOf(m.group(1)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 只读取系统进程列表里的命令行，用来识别受管 Chrome；不执行任何结束操作。 */
    static List<ChromeProcInfo> listChromeProcesses() {
        List<ChromeProcInfo> out = new ArrayList<>();
        try {
            if (isWindows()) {
                // 注意：不要在这里用双引号。ProcessBuilder 把 -Command 作为单个参数传给 Windows PowerShell 时，
                // 嵌套双引号会被吞掉导致脚本语法错误；改用单引号 + 字符串拼接。
                String ps = "Get-CimInstance Win32_Process -Filter 'Name=''chrome.exe''' "
                        + "| ForEach-Object { $_.ProcessId.ToString() + '|' + $_.CommandLine }";
                Process p = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps)
                        .redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(
                        p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        int bar = line.indexOf('|');
                        if (bar <= 0) continue;
                        long pid;
                        try { pid = Long.parseLong(line.substring(0, bar).trim()); } catch (Exception e) { continue; }
                        out.add(new ChromeProcInfo(pid, line.substring(bar + 1)));
                    }
                }
                p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            } else if (new File("/proc").isDirectory()) {
                // Linux / Android：/proc/<pid>/cmdline 是 NUL 分隔的 argv，不依赖 pkill 的模糊匹配
                try (var stream = Files.list(Path.of("/proc"))) {
                    for (Path dir : stream.toList()) {
                        String name = dir.getFileName().toString();
                        if (name.isEmpty() || !name.chars().allMatch(Character::isDigit)) continue;
                        long pid;
                        try { pid = Long.parseLong(name); } catch (Exception e) { continue; }
                        if (pid == ProcessHandle.current().pid()) continue;
                        try {
                            byte[] raw = Files.readAllBytes(dir.resolve("cmdline"));
                            if (raw.length == 0) continue;
                            String cmd = new String(raw, StandardCharsets.UTF_8).replace('\0', ' ').trim();
                            if (cmd.isEmpty()) continue;
                            String lower = cmd.toLowerCase(Locale.ROOT);
                            if (!lower.contains("chrome") && !lower.contains("chromium")) continue;
                            out.add(new ChromeProcInfo(pid, cmd));
                        } catch (Exception ignored) {
                        }
                    }
                }
            } else {
                // macOS 等没有 /proc 的类 Unix：ps 读取 pid + 完整命令行
                Process p = new ProcessBuilder("ps", "-axo", "pid=,command=")
                        .redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(
                        p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        String s = line.trim();
                        int sp = s.indexOf(' ');
                        if (sp <= 0) continue;
                        long pid;
                        try { pid = Long.parseLong(s.substring(0, sp).trim()); } catch (Exception e) { continue; }
                        String cmd = s.substring(sp + 1);
                        String lower = cmd.toLowerCase(Locale.ROOT);
                        if (!lower.contains("chrome") && !lower.contains("chromium")) continue;
                        out.add(new ChromeProcInfo(pid, cmd));
                    }
                }
                p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.debug("扫描 Chrome 进程失败: {}", e.toString());
        }
        return out;
    }

    private Path managedDataDir() {
        File base = new File(System.getProperty("user.dir"));
        File homeDir = new File(superstarHome);
        if (!homeDir.isAbsolute()) homeDir = new File(base, superstarHome);
        return homeDir.toPath().resolve("data").toAbsolutePath().normalize();
    }

    /** 进程是否当前某个存活 Python 任务进程的后代（Chrome 由 bridge 拉起，天然是它的后代）。 */
    private boolean isDescendantOfLiveBridge(long pid) {
        for (Process bridge : running.values()) {
            try {
                if (bridge != null && bridge.isAlive()
                        && bridge.toHandle().descendants().anyMatch(h -> h.pid() == pid)) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * 清扫失效任务残留的受管 Chrome。
     * onlyTaskId == null：全量扫描（定时任务 / 启动清理），只杀不属于任何存活 bridge 后代的受管进程。
     * onlyTaskId != null：只清理这个任务自己的 profile（任务 finally 用）。
     * 不再使用 pkill / 模糊 marker 全局杀进程。
     */
    private int sweepOrphanChromeFor(Long onlyTaskId) {
        try {
            Path root = managedDataDir();
            int killed = 0;
            for (ChromeProcInfo info : listChromeProcesses()) {
                String profile = managedProfileOf(info.command, root);
                if (profile == null) continue;
                Long owner = ownerTaskOf(profile);
                if (owner == null) continue;
                if (onlyTaskId != null && !onlyTaskId.equals(owner)) continue;
                // 关键：属于当前存活任务进程树的 Chrome 一律不动（即使 sweep 与任务并发执行）
                if (isDescendantOfLiveBridge(info.pid)) continue;
                try {
                    killProcess(String.valueOf(info.pid));
                    killed++;
                } catch (Exception ignored) {
                }
            }
            if (killed > 0) {
                if (onlyTaskId == null) log.info("清扫僵尸 Chrome：回收 {} 个仅属于失效任务的受管进程", killed);
                else log.debug("任务 {} 回收残留 Chrome：{} 个进程", onlyTaskId, killed);
            }
            return killed;
        } catch (Exception e) {
            log.debug("清扫 Chrome 失败: {}", e.toString());
            return 0;
        }
    }

    /**
     * 清扫僵尸 Chrome：只处理本服务 data 目录下、带受管 chrome-profile-<taskId>-<ts> 的进程，
     * 并且只清理已不属于任何存活任务进程的孤儿。每 3 分钟跑一次，任务结束也会精确调用一次。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 180_000)
    public void sweepOrphanChrome() {
        sweepOrphanChromeFor(null);
    }

    private static void killProcess(String pid) {
        try {
            if (isWindows()) {
                new ProcessBuilder("taskkill", "/PID", pid, "/T", "/F")
                        .start().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            } else {
                new ProcessBuilder("kill", "-9", pid)
                        .start().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Exception ignored) {
        }
    }

    /** 统一的子进程构造：相对路径按 user.dir 解析，stderr 并入 stdout。 */
    private ProcessBuilder bridgeProcess() {
        java.io.File base = new java.io.File(System.getProperty("user.dir"));
        java.io.File bridgeFile = new java.io.File(bridge);
        if (!bridgeFile.isAbsolute()) bridgeFile = new java.io.File(base, bridge);
        java.io.File homeDir = new java.io.File(superstarHome);
        if (!homeDir.isAbsolute()) homeDir = new java.io.File(base, superstarHome);

        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", bridgeFile.getAbsolutePath());
        pb.directory(base);
        pb.redirectErrorStream(true);
        pb.environment().put("SUPERSTAR_HOME", homeDir.getAbsolutePath());
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        return pb;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** 任务归属校验：只有本人（或管理员）能看事件、发验证码、停止、续跑。 */
    public boolean isOwner(Long taskId, Long userId) {
        TaskEntity t = taskMapper.selectById(taskId);
        return t != null && t.getUserId() != null && t.getUserId().equals(userId)
                && (t.getUserDeleted() == null || t.getUserDeleted() == 0);
    }

    /** 取任务所属账号当前配置里的 Key（库里只有密文，这里拿明文）。 */
    private String keyFor(Long userId) {
        try {
            if (userId == null) return "";
            com.superstar.web.entity.AppUser u = userMapperRef.selectById(userId);
            if (u == null) return "";
            return configService.currentPlainKey(u.getCxUsername());
        } catch (Exception e) {
            log.warn("回填 api_key 失败（本次任务按未配置 AI 处理）: {}", e.toString());
            return "";
        }
    }

    /** 该用户当前被封禁的板块（video/document/quiz/homework，逗号分隔）。 */
    private String banFlagsOf(Long userId) {
        try {
            if (userId == null) return "";
            com.superstar.web.entity.AppUser u = userMapperRef.selectById(userId);
            return u == null || u.getBanFlags() == null ? "" : u.getBanFlags();
        } catch (Exception e) {
            return "";
        }
    }

    /** 该用户排队中 + 运行中的任务。 */
    public List<TaskEntity> activeOf(Long userId) {
        if (userId == null) return List.of();
        return taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq("user_id", userId)
                .in("status", List.of("PENDING", "RUNNING")));
    }

    /** 整号封禁：立刻停掉这个人所有排队中 / 运行中的任务。返回停掉的数量。 */
    public int stopAllOf(Long userId) {
        int n = 0;
        for (TaskEntity t : activeOf(userId)) {
            try {
                stop(t.getId());
                n++;
            } catch (Exception e) {
                log.warn("停止任务 {} 失败: {}", t.getId(), e.toString());
            }
        }
        if (n > 0) log.info("用户 {} 被封禁，已停止 {} 个任务", userId, n);
        return n;
    }

    /**
     * 板块封禁：给正在跑的任务下发 deny 指令，只停对应泳道，其它板块继续。
     * 只对已经在跑的进程有效；还没启动的会在开跑前被 applyBans 过滤掉。
     */
    public int denyModules(Long userId, List<String> modules) {
        if (modules == null || modules.isEmpty()) return 0;
        int n = 0;
        for (TaskEntity t : activeOf(userId)) {
            if (sendCommand(t.getId(), Map.of("cmd", "deny", "modules", modules))) n++;
        }
        if (n > 0) log.info("用户 {} 的板块被封禁 {}，已通知 {} 个运行中任务", userId, modules, n);
        return n;
    }

    @PostConstruct
    public void init() {
        poolSize = Math.max(1, settingsService.getInt("pool_size", poolSize));
        // 单线程调度器：定时兜底 + 事件唤醒（create/stop/任务结束/调优先级/调并发都会主动唤醒）
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                dispatch();
            } catch (Exception e) {
                log.warn("调度扫描异常: {}", e.toString());
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
        log.info("任务调度器已启动：全局并发上限 {}（每个运行中任务一个独立 Python 进程）", poolSize);
    }

    /** 同时占用中的任务数（PENDING + RUNNING）。 */
    public long activeCount(Long userId) {
        return taskMapper.selectCount(new QueryWrapper<TaskEntity>()
                .eq("user_id", userId)
                .in("status", java.util.List.of("PENDING", "RUNNING")));
    }

    public TaskEntity create(Long userId, String account, String configText, int quota) {
        // 同一用户的「查活跃任务数 + 插入」放进同一个数据库事务，并用 app_user 行锁串行化：
        // 并发创建（跨线程 / 未来跨 JVM 实例）不会同时通过配额检查。
        TaskEntity t = txTemplate.execute(status -> {
            if (userId != null) {
                userMapperRef.lockUserForTaskCreate(userId);
            }
            long active = activeCount(userId);
            if (quota > 0 && active >= quota) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                        "已达并发上限（" + active + "/" + quota + "）：请等当前任务结束，或联系管理员调高配额");
            }
            TaskEntity nt = new TaskEntity();
            nt.setUserId(userId);
            nt.setAccount(account);
            nt.setConfigText(configText);
            nt.setStatus("PENDING");
            nt.setRetryCount(0);
            nt.setPriority(0);
            nt.setCreatedAt(LocalDateTime.now());
            nt.setExecutionId(java.util.UUID.randomUUID().toString().replace("-", ""));
            taskMapper.insert(nt);
            // 与插入任务同一事务：校验课程数/启动次数/额度并预占；不满足则整个事务回滚
            quotaService.reserveForNewTask(nt);
            return nt;
        });
        if (t == null) throw new IllegalStateException("创建任务失败");
        admin.signal("queue");                       // 管理端实时刷新
        try {
            admin.signal("queue");                       // 新任务入队：管理端列表实时更新
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        wakeScheduler();
        return t;
    }

    public List<TaskEntity> list(Long userId) {
        List<TaskEntity> all = taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq(userId != null, "user_id", userId).eq("user_deleted", 0).orderByDesc("id"));
        // 给排队中的任务标上序号（前端显示"第 N 位，等待中"）
        List<TaskEntity> queue = queue();
        for (TaskEntity t : all) {
            if (!"PENDING".equals(t.getStatus())) continue;
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).getId().equals(t.getId())) {
                    t.setQueuePos(i + 1);
                    break;
                }
            }
        }
        return all;
    }

    private void putSeqForBroadcast() { }

    public int runningCount() {
        // 用 runtimes：正在占着并发槽的任务（含刚领取、进程还在启动中的）
        return runtimes.size();
    }

    public int getPoolSize() {
        return poolSize;
    }

    public void setPoolSize(int size) {
        this.poolSize = Math.max(1, Math.min(20, size));
        wakeScheduler();
        try {
            settingsService.put("pool_size", String.valueOf(this.poolSize));
        } catch (Exception ignored) {
        }
        log.info("并发上限调整为 {}（已写入数据库）", this.poolSize);
        admin.signal("queue");
    }

    public List<TaskEvent> events(Long taskId) {
        return events(taskId, null, null);
    }

    /**
     * 历史日志分页查询：返回 beforeSeq 之前最近 limit 条（按 seq 升序返回给前端）。
     * 不传参数默认最近 2000 条，避免单个请求把整个长日志拉出来；更早日志用 nextBeforeSeq=当前结果最小 seq 继续查。
     */
    public List<TaskEvent> events(Long taskId, Integer limit, Long beforeSeq) {
        int lim = limit == null ? 2000 : Math.max(1, Math.min(limit, 5000));
        QueryWrapper<TaskEvent> q = new QueryWrapper<TaskEvent>().eq("task_id", taskId);
        if (beforeSeq != null && beforeSeq > 0) q.lt("seq", beforeSeq);
        q.orderByDesc("seq").last("limit " + lim);
        List<TaskEvent> list = new java.util.ArrayList<>(eventMapper.selectList(q));
        java.util.Collections.reverse(list);
        return list;
    }

    /** 定时清理过期普通日志：DEBUG/INFO/ERROR 分级保留；task 最终报告等非 log 事件与运行中/排队任务必要事件不删除。 */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${superstar.log-retention.cleanup-interval-ms:21600000}", initialDelay = 120000)
    public void cleanupOldLogEvents() {
        try {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            int n = 0;
            String[] levels = {"DEBUG", "INFO", "WARN", "ERROR", "FATAL"};
            int[] days = {keepDebugDays, keepInfoDays, keepInfoDays, keepErrorDays, keepErrorDays};
            for (int i = 0; i < levels.length; i++) {
                String lv = levels[i];
                java.time.LocalDateTime cutoff = now.minusDays(Math.max(1, days[i]));
                n += eventMapper.delete(new QueryWrapper<TaskEvent>()
                        .eq("type", "log")
                        .lt("created_at", cutoff)
                        .notInSql("task_id", "SELECT id FROM task WHERE status IN ('PENDING','RUNNING')")
                        .and(w -> w.like("payload", "%\"level\":\"" + lv + "\"%")
                                .or().like("payload", "%\"level\": \"" + lv + "\"%")));
            }
            if (n > 0) log.info("日志保留清理完成：删除过期普通日志 {} 条（DEBUG {} 天 / INFO {} 天 / ERROR-FATAL {} 天）",
                    n, keepDebugDays, keepInfoDays, keepErrorDays);
        } catch (Exception e) {
            log.warn("日志保留清理失败（不影响任务执行）: {}", e.toString());
        }
    }

    /** 前端弹窗提交的验证码：转发给正在跑的 Python 进程。 */
    public boolean sendCaptcha(Long taskId, String value) {
        return sendCommand(taskId, Map.of("cmd", "captcha", "value", value == null ? "" : value));
    }

    /** 人脸/扫码完成后重跑：用同一份配置再建一轮任务。 */
    public Long resume(Long taskId, int quota) {
        TaskEntity old = taskMapper.selectById(taskId);
        if (old == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "任务不存在");
        }
        return create(old.getUserId(), old.getAccount(), old.getConfigText(), quota).getId();
    }

    /** 管理端：待跑队列（按优先级、id 排序）。 */
    public List<TaskEntity> queue() {
        return taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq("status", "PENDING").eq("admin_deleted", 0).orderByDesc("priority").orderByAsc("id"));
    }

    /** 管理端：改优先级（越大越先跑）。 */
    public boolean setPriority(Long taskId, int priority) {
        TaskEntity t = taskMapper.selectById(taskId);
        if (t == null) return false;
        t.setPriority(priority);
        t.setPriorityChangedAt(java.time.LocalDateTime.now());
        taskMapper.updateById(t);
        try {   // priority 变更：两端都要刷新队列顺序
            admin.signal("queue");
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        wakeScheduler();
        admin.signal("queue");
        return true;
    }

    /** 管理端：上移/下移（swap 与相邻任务的优先级）。 */
    public boolean move(Long taskId, int delta) {
        List<TaskEntity> list = queue();
        int idx = -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).getId().equals(taskId)) idx = i;
        if (idx < 0) return false;
        int target = idx + (delta > 0 ? -1 : 1);   // delta>0 = 上移（更靠前跑）
        if (target < 0 || target >= list.size()) return false;
        TaskEntity a = list.get(idx);
        TaskEntity b = list.get(target);
        int pa = a.getPriority() == null ? 0 : a.getPriority();
        int pb = b.getPriority() == null ? 0 : b.getPriority();
        // 通过"基准 + 序号"保证交换后顺序稳定
        a.setPriority(pb + (delta > 0 ? 1 : -1));
        b.setPriority(pa + (delta > 0 ? -1 : 1));
        a.setPriorityChangedAt(java.time.LocalDateTime.now());
        b.setPriorityChangedAt(java.time.LocalDateTime.now());
        try {
            admin.signal("queue");
            if (a.getUserId() != null) userSocket.signal(a.getUserId(), "tasks");
            if (b.getUserId() != null && !b.getUserId().equals(a.getUserId())) {
                userSocket.signal(b.getUserId(), "tasks");
            }
        } catch (Exception ignored) {
        }
        taskMapper.updateById(a);
        taskMapper.updateById(b);
        wakeScheduler();
        admin.signal("queue");
        return true;
    }

    /** 删除单条任务记录（正在跑的不给删，先停）。 */
    /** 停掉某个用户所有在跑/排队中的任务（封禁、停权时用）。 */
    public int stopAllOfUser(Long userId) {
        int n = 0;
        for (TaskEntity t : taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq("user_id", userId).in("status", java.util.List.of("RUNNING", "PENDING")))) {
            try {
                stop(t.getId());
                n++;
            } catch (Exception ignored) {
            }
        }
        return n;
    }

    /** 用户删除自己的任务记录：只从用户端隐藏（user_deleted=1），管理员端仍可见；管理员也删除后才物理清理。 */
    public boolean deleteTaskByUser(Long taskId, Long userId) {
        return softDeleteTask(taskId, false, userId);
    }

    /** 管理员删除任务记录：只从管理员端隐藏（admin_deleted=1），用户端仍可见；用户也删除后才物理清理。 */
    public boolean deleteTaskByAdmin(Long taskId) {
        return softDeleteTask(taskId, true, null);
    }

    private boolean softDeleteTask(Long taskId, boolean byAdmin, Long actorUserId) {
        TaskEntity t;
        synchronized (schedLock) {
            t = taskMapper.selectById(taskId);
            if (t == null) return false;
            if (!byAdmin && (actorUserId == null || t.getUserId() == null || !t.getUserId().equals(actorUserId))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "任务不存在");
            }
            if ("RUNNING".equals(t.getStatus()) || "PENDING".equals(t.getStatus()) || runtimes.containsKey(taskId)) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "任务正在运行或排队中，请先停止任务再删除");
            }
            boolean userGone = t.getUserDeleted() != null && t.getUserDeleted() == 1;
            boolean adminGone = t.getAdminDeleted() != null && t.getAdminDeleted() == 1;
            // 对方已经删过：双方都删了，真正物理清理任务与日志
            if (byAdmin ? userGone : adminGone) {
                eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", taskId));
                return taskMapper.deleteById(taskId) > 0;
            }
            taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                    .eq("id", taskId)
                    .set(byAdmin ? "admin_deleted" : "user_deleted", 1));
        }
        try {
            admin.signal("queue");
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        return true;
    }

    public int deleteIdleTasksByUser(Long userId) {
        return deleteIdleTasksInternal(false, userId);
    }

    public int deleteIdleTasksByAdmin() {
        return deleteIdleTasksInternal(true, null);
    }

    /** 清理已结束任务记录：按当前操作方单侧软删除；双方都删过则物理删除。返回处理的记录数。 */
    private int deleteIdleTasksInternal(boolean byAdmin, Long userId) {
        List<TaskEntity> list = taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq(!byAdmin && userId != null, "user_id", userId)
                .eq(byAdmin ? "admin_deleted" : "user_deleted", 0)
                .in("status", java.util.List.of("DONE", "FAILED", "STOPPED")));
        int n = 0;
        synchronized (schedLock) {
            for (TaskEntity t : list) {
                TaskEntity fresh = taskMapper.selectById(t.getId());
                if (fresh == null) continue;
                if (!java.util.List.of("DONE", "FAILED", "STOPPED").contains(fresh.getStatus())) continue;
                boolean userGone = fresh.getUserDeleted() != null && fresh.getUserDeleted() == 1;
                boolean adminGone = fresh.getAdminDeleted() != null && fresh.getAdminDeleted() == 1;
                if (byAdmin ? userGone : adminGone) {
                    eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", fresh.getId()));
                    if (taskMapper.deleteById(fresh.getId()) > 0) n++;
                } else {
                    taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                            .eq("id", fresh.getId())
                            .set(byAdmin ? "admin_deleted" : "user_deleted", 1));
                    n++;
                }
            }
        }
        try {
            admin.signal("queue");
            if (!byAdmin && userId != null) userSocket.signal(userId, "tasks");
        } catch (Exception ignored) {
        }
        return n;
    }

    public void stop(Long taskId) {
        TaskRuntime rt;
        synchronized (schedLock) {
            // 和调度器领取任务使用同一把锁：先落库 STOPPED，再取消已登记的运行对象。
            // 若调度器已把任务标成 RUNNING，它一定已经把 TaskRuntime 放进 runtimes，不会被漏掉。
            try {
                taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                        .eq("id", taskId)
                        .in("status", List.of("PENDING", "RUNNING"))
                        .set("status", "STOPPED")
                        .set("finished_at", LocalDateTime.now()));
            } catch (Exception e) {
                log.warn("停止任务 {} 更新状态失败: {}", taskId, e.toString());
            }
            rt = runtimes.get(taskId);
        }
        if (rt != null) rt.cancel();   // 与 startIfActive 同锁：启动前取消就不会启动，启动后取消立刻杀进程树
        quotaService.releaseUnconfirmedForTask(taskId, "用户停止任务（未确认启动）");
        admin.signal("queue");
        wakeScheduler();
    }

    // ------------------------------------------------------------ 调度 ----
    /** 唤醒单线程调度器（只投递一个调度任务，不创建等待线程）。 */
    private void wakeScheduler() {
        try {
            scheduler.execute(() -> {
                try {
                    dispatch();
                } catch (Exception e) {
                    log.warn("调度异常: {}", e.toString());
                }
            });
        } catch (Exception ignored) {
        }
    }

    /**
     * 单线程调度核心：只有这里领取 PENDING 任务并占用并发槽。
     * 等待中的任务只存在数据库里，不再为每个任务创建一个 sleep 轮询线程。
     */
    private void dispatch() {
        synchronized (schedLock) {
            int limit = Math.max(1, Math.min(MAX_TASK_WORKERS, poolSize));
            int free = limit - runtimes.size();
            if (free <= 0) return;
            List<TaskEntity> waiting;
            try {
                waiting = taskMapper.selectList(new QueryWrapper<TaskEntity>()
                        .eq("status", "PENDING").orderByDesc("priority").orderByAsc("id"));
            } catch (Exception e) {
                log.debug("调度查询队列失败: {}", e.toString());
                return;
            }
            for (TaskEntity t : waiting) {
                if (free <= 0) break;
                Long id = t.getId();
                if (id == null || runtimes.containsKey(id)) continue;
                if (t.getExecutionId() == null || t.getExecutionId().isBlank()) {
                    String eid = java.util.UUID.randomUUID().toString().replace("-", "");
                    try {
                        taskMapper.update(null, new UpdateWrapper<TaskEntity>().eq("id", id).set("execution_id", eid));
                        t.setExecutionId(eid);
                    } catch (Exception e) {
                        log.warn("任务 {} 补 executionId 失败: {}", id, e.toString());
                    }
                }
                TaskRuntime rt = new TaskRuntime(id, this::killTree);
                runtimes.put(id, rt);   // 先登记并发槽，stop 才能看到并取消
                boolean claimed = false;
                try {
                    claimed = taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                            .eq("id", id).eq("status", "PENDING").set("status", "RUNNING")) > 0;
                } catch (Exception e) {
                    log.warn("领取任务 {} 失败: {}", id, e.toString());
                }
                if (!claimed) {
                    runtimes.remove(id, rt);
                    continue;
                }
                try {
                    execPool.execute(() -> executeTask(id, rt));
                    free--;
                } catch (Exception e) {
                    runtimes.remove(id, rt);
                    log.warn("提交任务 {} 到执行池失败: {}", id, e.toString());
                    try {
                        taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                                .eq("id", id).eq("status", "RUNNING")
                                .set("status", "FAILED")
                                .set("error_msg", "调度线程池繁忙: " + e.getMessage())
                                .set("finished_at", LocalDateTime.now()));
                    } catch (Exception ignored) {
                    }
                    socket.broadcast(id, "{\"type\":\"status\",\"status\":\"FAILED\"}");
                    admin.signal("queue");
                }
            }
        }
    }

    /** 真正执行一个已领取的任务；进程启动与停止之间的竞态由 TaskRuntime 原子控制。 */
    private void executeTask(Long taskId, TaskRuntime rt) {
        TaskEntity task;
        try {
            task = taskMapper.selectById(taskId);
        } catch (Exception e) {
            log.warn("读取已领取任务 {} 失败: {}", taskId, e.toString());
            runtimes.remove(taskId, rt);
            wakeScheduler();
            return;
        }
        if (task == null || !"RUNNING".equals(task.getStatus())) {
            runtimes.remove(taskId, rt);
            wakeScheduler();
            return;
        }
        String executionId = task.getExecutionId();
        if (executionId == null || executionId.isBlank()) {
            executionId = java.util.UUID.randomUUID().toString().replace("-", "");
            taskMapper.update(null, new UpdateWrapper<TaskEntity>().eq("id", taskId).set("execution_id", executionId));
            task.setExecutionId(executionId);
        }
        socket.broadcast(taskId, "{\"type\":\"status\",\"status\":\"RUNNING\"}");
        admin.signal("queue");

        boolean captcha = false;
        Process procRef = null;
        Integer exitCode = null;
        String failure = null;
        boolean startConfirmed = false;
        try {
            String cfg = task.getConfigText() == null ? "" : task.getConfigText();
            // 库里存的是脱敏 ini（api_key 为空），真正执行前用当前账号的 Key 回填
            cfg = iniBuilder.injectAiKey(cfg, keyFor(task.getUserId()));
            // 图片题：回填当前用户自己在「高级设置」保存的识图 AI 配置（Key 加密存库，不写入任务 ini 快照）；
            // 未配置时 Python 端跳过图片题，不会拿文本 DeepSeek 硬猜图。
            try {
                if (task.getUserId() != null) {
                    com.superstar.web.entity.AppUser vu = userMapperRef.selectById(task.getUserId());
                    if (vu != null) {
                        var vc = configService.currentVision(vu.getCxUsername());
                        cfg = iniBuilder.injectVision(cfg, vc.baseUrl(), vc.model(), vc.apiKey());
                    }
                }
            } catch (Exception e) {
                log.warn("回填视觉模型配置失败（图片题将跳过）: {}", e.toString());
            }
            // 开跑前按最新封禁过滤：续跑 / 自动重试 / 旧配置快照都遵守
            cfg = iniBuilder.applyBans(cfg, banFlagsOf(task.getUserId()));
            try {
                if (task.getUserId() != null) {
                    com.superstar.web.entity.AppUser u2 = userMapperRef.selectById(task.getUserId());
                    if (u2 != null && u2.getCxCookies() != null) {
                        java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
                        java.nio.file.Files.createDirectories(dir);
                        java.nio.file.Path f = dir.resolve("cookies-" + u2.getId() + ".json");
                        var root = json.createObjectNode();
                        root.put("_username", u2.getCxUsername());
                        root.set("cookies", cookieVault.open(u2.getCxCookies()));
                        java.nio.file.Files.writeString(f, root.toString());
                        String cookiePath = f.toAbsolutePath().toString().replace("\\", "/");
                        cfg = cfg.replaceAll("(?m)^cookie_file =.*$", "cookie_file = " + cookiePath);
                        if (!cfg.contains("cookie_file")) {
                            cfg = cfg.replace("[storage]", "[storage]\ncookie_file = " + cookiePath);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            ProcessBuilder pb = bridgeProcess();
            pb.environment().put("SUPERSTAR_HOME",
                    java.nio.file.Path.of(superstarHome).toAbsolutePath().toString());
            String profileTag = "chrome-profile-" + taskId + "-" + System.currentTimeMillis();
            pb.environment().put("SUPERSTAR_PROFILE", profileTag);
            pb.environment().put("SUPERSTAR_START_ACK_TIMEOUT", String.valueOf(Math.max(1, startAckTimeout)));
            // 人脸：只有明确开启 face-auto-enabled 时才注入；当前默认暂停自动核验
            if (faceAutoEnabled) {
                try {
                    com.superstar.web.entity.AppUser fu = userMapperRef.selectById(task.getUserId());
                    if (fu != null && fu.getFaceY4m() != null && !fu.getFaceY4m().isBlank()) {
                        pb.environment().put("SUPERSTAR_FACE_Y4M", fu.getFaceY4m());
                        try {   // 同目录的 <账号>.jpg 用作接口提交
                            java.nio.file.Path p = java.nio.file.Path.of(fu.getFaceY4m());
                            String base = p.getFileName().toString().replaceAll("\\.y4m$", ".jpg");
                            java.nio.file.Path jpg = p.resolveSibling(base);
                            if (java.nio.file.Files.exists(jpg)) {
                                pb.environment().put("SUPERSTAR_FACE_JPG", jpg.toString());
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            pb.redirectErrorStream(false);
            final ProcessBuilder pbFinal = pb;
            // 关键：取消检查 + pb.start() + 登记 process 在 TaskRuntime 同一把锁内完成。
            // 如果用户在启动前点了停止，这里直接返回 null，绝不会再拉起 Python。
            Process proc = rt.startIfActive(pbFinal::start);
            if (proc == null) {
                return;
            }
            procRef = proc;
            running.put(taskId, proc);
            try {
                // 只更新 pid，不用旧的 task 实体回写 status（避免覆盖并发写入的 STOPPED）
                taskMapper.update(null, new UpdateWrapper<TaskEntity>()
                        .eq("id", taskId).set("pid", proc.pid()));
            } catch (Exception ignored) {
            }
            // stderr 必须由独立线程持续读走：第三方库/告警写满管道缓冲区会阻塞 Python，表现为整个任务卡死。
            // 只写 Java 日志（debug），不混入 stdout 的 JSONL 业务事件流。
            final Long errTaskId = taskId;
            Thread stderrDrainer = new Thread(() -> {
                try (BufferedReader err = new BufferedReader(new InputStreamReader(
                        proc.getErrorStream(), StandardCharsets.UTF_8))) {
                    String el;
                    int errLines = 0;
                    while ((el = err.readLine()) != null) {
                        String msg = el.trim();
                        if (msg.isEmpty()) continue;
                        if (errLines < 50) {
                            log.debug("任务 {} stderr: {}", errTaskId,
                                    msg.length() > 500 ? msg.substring(0, 500) : msg);
                        }
                        errLines++;
                    }
                } catch (Exception ignored) {
                }
            }, "task-stderr-" + taskId);
            stderrDrainer.setDaemon(true);
            stderrDrainer.start();

            BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            stdins.put(taskId, stdin);
            if (rt.isCancelled()) return;
            if (!writeCommand(stdin, Map.of(
                    "cmd", "start", "config", cfg,
                    "taskId", String.valueOf(taskId), "executionId", executionId))) {
                throw new java.io.IOException("向 Python 进程发送 start 指令失败");
            }

            AtomicInteger seq = new AtomicInteger();
            try (BufferedReader out = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    try {
                        JsonNode nd = json.readTree(line);
                        if (nd != null && "task_started".equals(nd.path("type").asText())) {
                            String eid = nd.path("executionId").asText("");
                            String tidText = nd.path("taskId").asText("");
                            boolean match = executionId.equals(eid)
                                    && (tidText.isBlank() || tidText.equals(String.valueOf(taskId)));
                            boolean ok = match && quotaService.confirmTaskStarted(taskId, executionId);
                            if (ok) startConfirmed = true;
                            else if (failure == null) failure = "后端未确认任务启动（额度不足、预占失效或任务已取消）";
                            if (!sendStartAck(stdin, taskId, executionId, ok)) {
                                if (failure == null) failure = "向 Python 进程发送启动确认失败";
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    handleLine(taskId, seq.incrementAndGet(), line);
                    if (line.contains("E1003")) captcha = true;
                    if (line.contains("\"type\":\"captcha\"") || line.contains("\"type\": \"captcha\"")) {
                        captcha = true;
                    }
                    if (line.contains("\"type\":\"scan\"") || line.contains("\"type\": \"scan\"")) {
                        scanSeen.add(taskId);
                    }
                }
            }
            exitCode = proc.waitFor();
        } catch (Exception e) {
            if (!rt.isCancelled()) {
                log.warn("任务 {} 异常: {}", taskId, e.toString());
                failure = e.toString();
            }
        } finally {
            // 异常退出时 bridge 可能还在跑：先结束本任务的 bridge 进程，再清理它名下的受管 Chrome
            if (procRef != null && procRef.isAlive()) {
                killTree(procRef);
                try {
                    procRef.waitFor(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
            // 只有 Python Core 发来匹配的 TASK_STARTED 并确认成功才扣费；之前任何失败/取消都释放预占，
            // 已确认启动后的执行失败/用户取消不退款（保留真实启动与消费记录）。
            if (!startConfirmed) {
                quotaService.releaseUnconfirmed(taskId, executionId,
                        rt.isCancelled() ? "用户取消任务（尚未确认启动）" : "任务在确认启动前失败，释放预占");
            }
            running.remove(taskId);
            stdins.remove(taskId);
            // 只清理本任务自己的、已经不属于任何存活 bridge 进程树的受管 Chrome
            sweepOrphanChromeFor(taskId);
            try {
                java.nio.file.Path data = java.nio.file.Path.of(superstarHome, "data");
                if (java.nio.file.Files.isDirectory(data)) {
                    try (var st = java.nio.file.Files.list(data)) {
                        for (java.nio.file.Path p : st.toList()) {
                            if (p.getFileName().toString().startsWith("chrome-profile-" + taskId + "-")) {
                                deleteTree(p);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            boolean cancelled = rt.isCancelled();
            TaskEntity latest = null;
            try {
                latest = taskMapper.selectById(taskId);
            } catch (Exception ignored) {
            }
            String finalStatus;
            if (cancelled || (latest != null && "STOPPED".equals(latest.getStatus()))) {
                finalStatus = "STOPPED";
            } else if (latest != null && ("DONE".equals(latest.getStatus()) || "FAILED".equals(latest.getStatus()))) {
                finalStatus = latest.getStatus();       // Python 的 task 事件已经落过最终状态
            } else if (failure != null) {
                finalStatus = "FAILED";
            } else if (procRef == null) {
                finalStatus = "FAILED";
                failure = "任务未能启动";
            } else {
                finalStatus = (exitCode != null && exitCode == 0) ? "DONE" : "FAILED";
                if ("FAILED".equals(finalStatus) && (failure == null || failure.isBlank())) {
                    failure = "Python 进程异常退出（exit=" + exitCode + "）";
                }
            }
            String errorMsg = task.getErrorMsg();
            if ("STOPPED".equals(finalStatus)) {
                if (errorMsg == null || errorMsg.isBlank()) errorMsg = "用户手动停止";
            } else if ("FAILED".equals(finalStatus) && failure != null && !failure.isBlank()) {
                errorMsg = failure;
            }
            UpdateWrapper<TaskEntity> finish = new UpdateWrapper<TaskEntity>()
                    .eq("id", taskId)
                    .set("status", finalStatus)
                    .set("finished_at", LocalDateTime.now());
            if (errorMsg != null && !errorMsg.isBlank()) finish.set("error_msg", errorMsg);
            if (!"STOPPED".equals(finalStatus)) finish.ne("status", "STOPPED");
            int updated = 0;
            try {
                updated = taskMapper.update(null, finish);
            } catch (Exception e) {
                log.warn("任务 {} 写入最终状态失败: {}", taskId, e.toString());
            }
            if (updated == 0) {
                try {
                    TaskEntity cur = taskMapper.selectById(taskId);
                    if (cur != null && "STOPPED".equals(cur.getStatus())) {
                        finalStatus = "STOPPED";
                    }
                } catch (Exception ignored) {
                }
            }
            task.setStatus(finalStatus);
            if (errorMsg != null && !errorMsg.isBlank()) task.setErrorMsg(errorMsg);
            runtimes.remove(taskId, rt);
            socket.broadcast(taskId, "{\"type\":\"status\",\"status\":\"" + finalStatus + "\"}");
            admin.signal("queue");
            wakeScheduler();

            // 人脸/扫码导致的失败：自动重试（其他失败不自动重试）
            boolean faceFail = scanSeen.remove(taskId) && "FAILED".equals(finalStatus) && !captcha;
            int used = task.getRetryCount() == null ? 0 : task.getRetryCount();
            if (faceFail && used < autoRetryFace) {
                final Long oldId = taskId;
                log.info("任务 {} 因人脸/扫码失败，{} 秒后自动重试（第 {}/{} 次）",
                        oldId, retryDelay, used + 1, autoRetryFace);
                socket.broadcast(oldId, "{\"type\":\"retry\",\"in\":"
                        + retryDelay + ",\"attempt\":" + (used + 1) + "}");
                retryPool.schedule(() -> {
                    try {
                        TaskEntity fresh = taskMapper.selectById(oldId);
                        TaskEntity nt = create(fresh.getUserId(), fresh.getAccount(),
                                               fresh.getConfigText(),
                                               Integer.MAX_VALUE);   // 重试不再卡旧配额
                        nt.setRetryCount(used + 1);
                        taskMapper.updateById(nt);
                        log.info("自动重试已排队: 新任务 {}", nt.getId());
                        socket.broadcast(oldId, "{\"type\":\"retry\",\"taskId\":" + nt.getId() + "}");
                    } catch (Exception e) {
                        log.warn("自动重试失败: {}", e.toString());
                    }
                }, retryDelay, TimeUnit.SECONDS);
            }
        }
    }

    /**
     * 向指定 Python 子进程写一条 JSONL 指令的唯一入口。
     * 序列化、写正文、换行、flush 全部在同一个 writer 锁内完成，避免多线程写入交错；
     * 不同任务进程各自使用自己的 BufferedWriter 作为锁对象，互不阻塞。
     */
    private boolean writeCommand(BufferedWriter w, Map<String, Object> cmd) {
        if (w == null) return false;
        boolean ok = BridgeCommandWriter.write(json, w, cmd);
        if (!ok) log.warn("向 Python 进程写指令失败（{}）", cmd.get("cmd"));
        return ok;
    }

    /** 按 taskId 取当前运行的 stdin 写入器，统一走 writeCommand。 */
    private boolean sendCommand(Long taskId, Map<String, Object> cmd) {
        if (taskId == null) return false;
        return writeCommand(stdins.get(taskId), cmd);
    }

    /** 回复 Python start_ack；与 captcha/deny/start 共用 writeCommand 同一把 writer 锁。 */
    private boolean sendStartAck(BufferedWriter w, Long taskId, String executionId, boolean ok) {
        boolean sent = writeCommand(w, Map.of("cmd", "start_ack", "taskId", String.valueOf(taskId),
                "executionId", executionId, "ok", ok));
        if (!sent) log.warn("发送 start_ack 失败: executionId={}", executionId);
        return sent;
    }

    private void handleLine(Long taskId, int seq, String line) {
        if (line.isBlank()) return;
        try {
            JsonNode node = json.readTree(line);
            TaskEvent ev = new TaskEvent();
            ev.setTaskId(taskId);
            ev.setSeq(seq);
            ev.setType(node.path("type").asText(""));
            ev.setPayload(line.length() > 8000 ? line.substring(0, 8000) : line);
            eventMapper.insert(ev);
            // 广播时补上 seq：前端才能增量追加、不重复
            String out = line;
            try {
                var node2 = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(line);
                node2.put("seq", seq);
                out = node2.toString();
            } catch (Exception ignored) {
            }
            socket.broadcast(taskId, out);

            // 收到 task 事件就立刻落状态：别等进程退出（进程可能还要几秒收尾）
            if ("task".equals(ev.getType())) {
                TaskEntity t = taskMapper.selectById(taskId);
                if (t != null) {
                    String st = node.path("status").asText("");
                    // 用户主动停止的保持"中断"：Python 收尾时发的 stopped 不该被记成失败
                    if ("STOPPED".equals(t.getStatus())) return;
                    if ("stopped".equals(st)) {
                        t.setStatus("STOPPED");
                    } else {
                        t.setStatus("finished".equals(st) ? "DONE" : "FAILED");
                    }
                    t.setFinishedAt(java.time.LocalDateTime.now());
                    taskMapper.updateById(t);
                }
            }
        } catch (Exception ignored) {
            // 不是 JSON（比如 Python 的告警输出），直接当日志推
            socket.broadcast(taskId, "{\"type\":\"log\",\"level\":\"WARN\",\"msg\":" + json.valueToTree(line) + "}");
        }
    }


    private void killTree(Process p) {
        try {
            if (System.getProperty("os.name").toLowerCase().contains("win")) {
                killProcess(String.valueOf(p.pid()));
            } else {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        } catch (Exception ignored) {
        }
    }

    /** 删除 N 天前的 chrome profile 目录（缓存很占地方）。 */
    public int cleanupOldProfiles(int days) {
        java.nio.file.Path data = java.nio.file.Path.of(superstarHome, "data");
        if (!java.nio.file.Files.isDirectory(data)) return 0;
        long cut = System.currentTimeMillis() - days * 24L * 3600 * 1000;
        int n = 0;
        try (var stream = java.nio.file.Files.list(data)) {
            for (java.nio.file.Path p : stream.toList()) {
                String name = p.getFileName().toString();
                if (!name.startsWith("chrome-profile")) continue;
                try {
                    if (java.nio.file.Files.getLastModifiedTime(p).toMillis() < cut) {
                        deleteTree(p);
                        n++;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            log.debug("清理 profile 目录失败: {}", e.toString());
        }
        return n;
    }

    private void deleteTree(java.nio.file.Path p) {
        try (var walk = java.nio.file.Files.walk(p)) {
            for (java.nio.file.Path x : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                try { java.nio.file.Files.deleteIfExists(x); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) {
        }
    }

    /** 启动时清理上次遗留的 Chrome（否则 renderer 会越攒越多，吃内存）。 */
    @jakarta.annotation.PostConstruct
    public void cleanupOrphanChrome() {
        // 只回收受管 profile 且不属于任何存活任务进程的 Chrome，不再全局 pkill/模糊匹配
        sweepOrphanChromeFor(null);
        int removed = cleanupOldProfiles(7);
        log.info("启动清理：已回收遗留的 Chrome 进程，删除 {} 个过期 profile 目录", removed);
    }

    /**
     * 启动时清理上一轮残留状态：
     * - PENDING 任务保留排队状态，交给调度器重新领取（不再因为“没有 PID”被误杀成 STOPPED）；
     * - RUNNING 任务属于上一个 JVM 的执行轮次，单实例模式下没有可靠归属信息，统一置为 STOPPED，
     *   不凭裸 PID 判断存活（PID 可能被系统复用），避免误认成自己的进程继续运行。
     */
    @jakarta.annotation.PostConstruct
    public void reapStale() {
        try {
            java.util.List<TaskEntity> runningList = taskMapper.selectList(
                    new QueryWrapper<TaskEntity>().eq("status", "RUNNING"));
            int stopped = 0;
            for (TaskEntity t : runningList) {
                TaskEntity patch = new TaskEntity();
                patch.setId(t.getId());
                patch.setStatus("STOPPED");
                patch.setFinishedAt(java.time.LocalDateTime.now());
                patch.setErrorMsg("服务重启，运行中的任务已中断（旧执行轮次不再恢复）");
                taskMapper.updateById(patch);
                socket.broadcast(t.getId(), "{\"type\":\"status\",\"status\":\"STOPPED\"}");
                stopped++;
            }
            long pending = taskMapper.selectCount(new QueryWrapper<TaskEntity>().eq("status", "PENDING"));
            if (stopped > 0) log.info("启动恢复：{} 个上次 RUNNING 的任务已置为 STOPPED", stopped);
            if (pending > 0) log.info("启动恢复：{} 个 PENDING 任务保留排队，等待调度器领取", pending);
            quotaService.reconcileReservations();
            wakeScheduler();
        } catch (Exception e) {
            log.debug("启动清理失败: {}", e.toString());
        }
    }

    @PreDestroy
    public void shutdown() {
        try {
            scheduler.shutdownNow();
        } catch (Exception ignored) {
        }
        try {
            retryPool.shutdownNow();
        } catch (Exception ignored) {
        }
        runtimes.values().forEach(TaskRuntime::cancel);
        running.values().forEach(this::killTree);
        execPool.shutdownNow();
    }
}
