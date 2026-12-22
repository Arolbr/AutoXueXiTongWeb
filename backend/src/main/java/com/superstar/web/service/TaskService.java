package com.superstar.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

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

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private static final Object QUEUE_LOCK = new Object();
    private final Map<Long, Process> running = new ConcurrentHashMap<>();
    /**
     * 已排队放行、但 Python 进程可能还没起来的任务。
     * 并发上限必须按它算：只看 running.size() 的话，几个任务会同时看到「还有空位」全部放行，
     * poolSize=2 也能一次跑起五六个。
     */
    private final java.util.Set<Long> admitted = ConcurrentHashMap.newKeySet();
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
                       com.superstar.web.ws.AdminSocket admin) {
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
    }

    public TaskEntity get(Long taskId) {
        return taskMapper.selectById(taskId);
    }


    /** 调 bridge 的 progress 命令，返回该课剩余任务点。 */
    /** 检查某用户的 cookie 是否还有效（代开任务前用）。 */
    public boolean checkCookie(com.superstar.web.entity.AppUser user) {
        try {
            java.nio.file.Path dir = java.nio.file.Path.of("data", "cookies");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path f = dir.resolve("cookies-" + user.getId() + ".json");
            var root = json.createObjectNode();
            root.put("_username", user.getCxUsername());
            root.set("cookies", json.readTree(user.getCxCookies() == null ? "{}" : user.getCxCookies()));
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
            w.write(json.writeValueAsString(Map.of("cmd", "check", "config", ini)));
            w.write("\n");
            w.flush();

            long deadline = System.currentTimeMillis() + 60_000;
            try (var r = new BufferedReader(new java.io.InputStreamReader(
                    proc.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while (System.currentTimeMillis() < deadline && (line = r.readLine()) != null) {
                    if (line.contains("\"check\"") && line.contains("\"type\"")) {
                        var node = json.readTree(line);
                        return node.path("ok").asBoolean(false);
                    }
                }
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
            root.set("cookies", json.readTree(user.getCxCookies() == null ? "{}" : user.getCxCookies()));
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
            w.write(json.writeValueAsString(Map.of(
                    "cmd", "progress", "courseKey", courseKey, "config", ini)));
            w.write("\n");
            w.flush();
            StringBuilder seen = new StringBuilder();
            try (var r = new BufferedReader(new java.io.InputStreamReader(
                    proc.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (seen.length() < 400) seen.append(line).append(" | ");
                    if (line.contains("\"progress\"") && line.contains("\"type\"")) {   // 兼容 {"type": "progress"} 的空格写法
                        var node = json.readTree(line);
                        try {
                            // 只缓存成功结果：失败（如 cookie 过期）下次要重新试
                            if (node.path("ok").asBoolean(false)) {
                                progressCache.put(user.getId(), courseKey, node.toString());
                            }
                        } catch (Exception ignored) {
                        }
                        return node;
                    }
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

    /**
     * 清扫僵尸 Chrome：命令行里带 chrome-profile-<taskId>- 的进程，
     * 如果那个任务已经不在 running 里，就直接杀掉。
     * 每 3 分钟跑一次，任务结束也会调用一次。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 180_000)
    public void sweepOrphanChrome() {
        try {
            String ps = "Get-CimInstance Win32_Process -Filter \"Name='chrome.exe'\" "
                    + "| Where-Object { $_.CommandLine -like '*chrome-profile*' } "
                    + "| ForEach-Object { \"$($_.ProcessId)|$($_.CommandLine)\" }";
            if (!isWindows()) {
                // Linux/macOS：按命令行片段杀掉我们自己的 Chrome
                try {
                    new ProcessBuilder("pkill", "-f", "chrome-profile")
                            .start().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
                return;
            }
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps)
                    .redirectErrorStream(true).start();
            try (var r = new BufferedReader(new java.io.InputStreamReader(
                    p.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                int killed = 0;
                while ((line = r.readLine()) != null) {
                    int bar = line.indexOf('|');
                    if (bar <= 0) continue;
                    String pidStr = line.substring(0, bar).trim();
                    String cmd = line.substring(bar + 1);
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("chrome-profile-(\\d+)-").matcher(cmd);
                    Long ownerTask = m.find() ? Long.valueOf(m.group(1)) : null;
                    boolean alive = ownerTask != null && running.containsKey(ownerTask);
                    if (!alive) {
                        try {
                            killProcess(pidStr);
                            killed++;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (killed > 0) log.info("清扫僵尸 Chrome：杀掉 {} 个进程", killed);
            }
        } catch (Exception e) {
            log.debug("清扫 Chrome 失败: {}", e.toString());
        }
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

    /** 杀掉命令行里带某段 profile 标识的 chrome（只动我们自己的，不碰用户浏览器）。 */
    public int killChromeByProfile(String marker) {
        if (marker == null || marker.isBlank()) return 0;
        String ps = "Get-CimInstance Win32_Process -Filter \"Name='chrome.exe'\" "
                + "| Where-Object { $_.CommandLine -like '*" + marker + "*' } "
                + "| ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }";
        try {
            if (!isWindows()) {
                try {
                    new ProcessBuilder("pkill", "-f", marker)
                            .start().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                    return 1;
                } catch (Exception e) {
                    return 0;
                }
            }
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps)
                    .redirectErrorStream(true).start();
            p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
            return 1;
        } catch (Exception e) {
            log.debug("清理 chrome 失败: {}", e.toString());
            return 0;
        }
    }

    /** 任务归属校验：只有本人（或管理员）能看事件、发验证码、停止、续跑。 */
    public boolean isOwner(Long taskId, Long userId) {
        TaskEntity t = taskMapper.selectById(taskId);
        return t != null && t.getUserId() != null && t.getUserId().equals(userId);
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
            BufferedWriter w = stdins.get(t.getId());
            if (w == null) continue;
            try {
                w.write(json.writeValueAsString(Map.of("cmd", "deny", "modules", modules)));
                w.write("\n");
                w.flush();
                n++;
            } catch (Exception e) {
                log.warn("下发 deny 到任务 {} 失败: {}", t.getId(), e.toString());
            }
        }
        if (n > 0) log.info("用户 {} 的板块被封禁 {}，已通知 {} 个运行中任务", userId, modules, n);
        return n;
    }

    @PostConstruct
    public void init() {
        poolSize = Math.max(1, settingsService.getInt("pool_size", poolSize));
        log.info("任务线程池上限 {}（每个任务会拉起一个独立 Python 进程）", poolSize);
    }

    /** 同时占用中的任务数（PENDING + RUNNING）。 */
    public long activeCount(Long userId) {
        return taskMapper.selectCount(new QueryWrapper<TaskEntity>()
                .eq("user_id", userId)
                .in("status", java.util.List.of("PENDING", "RUNNING")));
    }

    public TaskEntity create(Long userId, String account, String configText, int quota) {
        long active = activeCount(userId);
        if (quota > 0 && active >= quota) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                    "已达并发上限（" + active + "/" + quota + "）：请等当前任务结束，或联系管理员调高配额");
        }
        TaskEntity t = new TaskEntity();
        t.setUserId(userId);
        t.setUserId(userId);
        t.setAccount(account);
        t.setConfigText(configText);
        t.setStatus("PENDING");
        t.setRetryCount(0);
        t.setPriority(0);
        t.setCreatedAt(LocalDateTime.now());
        taskMapper.insert(t);
        admin.signal("queue");                       // 管理端实时刷新
        try {
            admin.signal("queue");                       // 新任务入队：管理端列表实时更新
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        pool.submit(() -> runTask(t.getId()));
        return t;
    }

    public List<TaskEntity> list(Long userId) {
        List<TaskEntity> all = taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq(userId != null, "user_id", userId).orderByDesc("id"));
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
        // 用 admitted：正在占着并发槽的任务（含刚放行、进程还在启动中的）
        return admitted.size();
    }

    public int getPoolSize() {
        return poolSize;
    }

    public void setPoolSize(int size) {
        this.poolSize = Math.max(1, Math.min(20, size));
        synchronized (QUEUE_LOCK) {
            QUEUE_LOCK.notifyAll();
        }
        try {
            settingsService.put("pool_size", String.valueOf(this.poolSize));
        } catch (Exception ignored) {
        }
        log.info("并发上限调整为 {}（已写入数据库）", this.poolSize);
        admin.signal("queue");
    }

    public List<TaskEvent> events(Long taskId) {
        return eventMapper.selectList(new QueryWrapper<TaskEvent>()
                .eq("task_id", taskId).orderByAsc("seq"));
    }

    /** 前端弹窗提交的验证码：转发给正在跑的 Python 进程。 */
    public boolean sendCaptcha(Long taskId, String value) {
        BufferedWriter w = stdins.get(taskId);
        if (w == null) return false;
        try {
            w.write(json.writeValueAsString(Map.of("cmd", "captcha", "value", value)));
            w.write("\n");
            w.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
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
                .eq("status", "PENDING").orderByDesc("priority").orderByAsc("id"));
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
        synchronized (QUEUE_LOCK) {
            QUEUE_LOCK.notifyAll();
        }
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
        synchronized (QUEUE_LOCK) {
            QUEUE_LOCK.notifyAll();
        }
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

    public boolean deleteTask(Long taskId) {
        TaskEntity t = taskMapper.selectById(taskId);
        if (t == null) return false;
        if ("RUNNING".equals(t.getStatus())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "任务正在运行，请先停止再删除");
        }
        eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", taskId));
        boolean gone = taskMapper.deleteById(taskId) > 0;
        try {   // 删除推送
            admin.signal("queue");
            if (t.getUserId() != null) userSocket.signal(t.getUserId(), "tasks");
        } catch (Exception ignored) {
        }
        return gone;
    }

    /** 清空所有"未在运行"的任务记录，返回删除条数。 */
    public int deleteIdleTasks(Long userId) {
        List<TaskEntity> list = taskMapper.selectList(new QueryWrapper<TaskEntity>()
                .eq(userId != null, "user_id", userId)
                .in("status", java.util.List.of("DONE", "FAILED", "STOPPED")));
        int n = 0;
        for (TaskEntity t : list) {
            eventMapper.delete(new QueryWrapper<TaskEvent>().eq("task_id", t.getId()));
            n += taskMapper.deleteById(t.getId());
        }
        return n;
    }

    public void stop(Long taskId) {
        Process p = running.get(taskId);
        // 先把状态落成 STOPPED：不然这一条会一直算在“并发占用”里，导致后续 429
        try {
            TaskEntity t = taskMapper.selectById(taskId);
            if (t != null && ("RUNNING".equals(t.getStatus()) || "PENDING".equals(t.getStatus()))) {
                t.setStatus("STOPPED");
                t.setFinishedAt(java.time.LocalDateTime.now());
                taskMapper.updateById(t);
            }
        } catch (Exception ignored) {
        }
        if (p != null) {
            try {
                BufferedWriter w = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
                w.write("{\"cmd\":\"stop\"}\n");
                w.flush();
            } catch (Exception ignored) {
            }
            killTree(p);
        }
        admin.signal("queue");
    }

    // ------------------------------------------------------------ 执行 ----
    /**
     * 排队：优先级大的先跑；同优先级按 id 先后。
     * 用轮询 + 全局锁实现，不引入额外调度框架。
     */
    private void awaitTurn(Long taskId) {
        final Object lock = QUEUE_LOCK;
        while (true) {
            synchronized (lock) {
                TaskEntity me = taskMapper.selectById(taskId);
                if (me == null || "STOPPED".equals(me.getStatus())) return;
                int myPriority = me.getPriority() == null ? 0 : me.getPriority();
                java.util.List<TaskEntity> waiting = taskMapper.selectList(
                        new QueryWrapper<TaskEntity>().eq("status", "PENDING"));
                boolean ahead = waiting.stream().anyMatch(t -> {
                    if (t.getId().equals(taskId)) return false;
                    int p = t.getPriority() == null ? 0 : t.getPriority();
                    return p > myPriority || (p == myPriority && t.getId() < taskId);
                });
                boolean free = admitted.size() < poolSize;
                if (!ahead && free) {
                    admitted.add(taskId);       // 先占位，再落状态，避免并发绕过上限
                    me.setStatus("RUNNING");
                    taskMapper.updateById(me);
                    return;
                }
            }
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void runTask(Long taskId) {
        TaskEntity task = taskMapper.selectById(taskId);
        if (task == null) return;
        awaitTurn(taskId);
        task = taskMapper.selectById(taskId);
        if (task == null || "STOPPED".equals(task.getStatus())) return;
        task.setStatus("RUNNING");
        taskMapper.updateById(task);
        socket.broadcast(taskId, "{\"type\":\"status\",\"status\":\"RUNNING\"}");
        admin.signal("queue");

        boolean captcha = false;
        try {
            String cfg = task.getConfigText() == null ? "" : task.getConfigText();
            // 库里存的是脱敏 ini（api_key 为空），真正执行前用当前账号的 Key 回填
            cfg = iniBuilder.injectAiKey(cfg, keyFor(task.getUserId()));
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
                        root.set("cookies", json.readTree(u2.getCxCookies()));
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
            // 人脸：该用户自己的 y4m，没有就不设（走人工）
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
            pb.redirectErrorStream(false);
            Process proc = pb.start();
            running.put(taskId, proc);
            task.setPid(proc.pid());
            taskMapper.updateById(task);

            BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            stdin.write(json.writeValueAsString(Map.of("cmd", "start", "config", cfg)));
            stdin.write("\n");
            stdin.flush();
            stdins.put(taskId, stdin);

            AtomicInteger seq = new AtomicInteger();
            try (BufferedReader out = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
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
            int code = proc.waitFor();
            // 状态可能已由 task 事件写成 FAILED/DONE；别用退出码覆盖
            TaskEntity latest0 = taskMapper.selectById(taskId);
            if (latest0 != null && ("DONE".equals(latest0.getStatus())
                    || "FAILED".equals(latest0.getStatus())
                    || "STOPPED".equals(latest0.getStatus()))) {
                task.setStatus(latest0.getStatus());
            } else {
                task.setStatus(code == 0 ? "DONE" : "FAILED");
            }
        } catch (Exception e) {
            log.warn("任务 {} 异常: {}", taskId, e.toString());
            task.setStatus("FAILED");
            task.setErrorMsg(e.toString());
        } finally {
            killChromeByProfile("chrome-profile-" + taskId + "-");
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
            running.remove(taskId);
            admitted.remove(taskId);
            stdins.remove(taskId);
            task.setFinishedAt(LocalDateTime.now());
            // 用户主动停止的：DB 里已经是 STOPPED，别用退出码把它改回 FAILED
            try {
                TaskEntity latest = taskMapper.selectById(taskId);
                if (latest != null && "STOPPED".equals(latest.getStatus())) {
                    task.setStatus("STOPPED");
                    if (task.getErrorMsg() == null || task.getErrorMsg().isBlank()) {
                        task.setErrorMsg("用户手动停止");
                    }
                }
            } catch (Exception ignored) {
            }
            taskMapper.updateById(task);
            socket.broadcast(taskId, "{\"type\":\"status\",\"status\":\"" + task.getStatus() + "\"}");
            admin.signal("queue");

            // 人脸/扫码导致的失败：自动重试
            boolean faceFail = scanSeen.remove(taskId) && "FAILED".equals(task.getStatus()) && !captcha;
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
                }, retryDelay, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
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
        killChromeByProfile("chrome-profile");
        int removed = cleanupOldProfiles(7);
        log.info("启动清理：已回收遗留的 Chrome 进程，删除 {} 个过期 profile 目录", removed);
    }

    /** 启动时清理僵尸任务：进程不在了却还是 RUNNING/PENDING 的，置为 STOPPED。 */
    @jakarta.annotation.PostConstruct
    public void reapStale() {
        try {
            java.util.List<TaskEntity> list = taskMapper.selectList(
                    new QueryWrapper<TaskEntity>().in("status", java.util.List.of("RUNNING", "PENDING")));
            int n = 0;
            for (TaskEntity t : list) {
                boolean alive = t.getPid() != null
                        && ProcessHandle.of(t.getPid()).map(ProcessHandle::isAlive).orElse(false);
                if (!alive) {
                    t.setStatus("STOPPED");
                    t.setFinishedAt(java.time.LocalDateTime.now());
                    t.setErrorMsg("进程已退出，启动时自动回收");
                    taskMapper.updateById(t);
                    n++;
                }
            }
            if (n > 0) log.info("启动清理：{} 个僵尸任务已置为 STOPPED", n);
        } catch (Exception e) {
            log.debug("启动清理失败: {}", e.toString());
        }
    }

    @PreDestroy
    public void shutdown() {
        running.values().forEach(this::killTree);
        pool.shutdownNow();
    }
}
