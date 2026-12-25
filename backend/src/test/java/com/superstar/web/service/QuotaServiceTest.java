package com.superstar.web.service;

import com.superstar.web.entity.TaskEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 卡密/额度/任务限制真实 SQL + 事务 + 行锁回归测试（H2 MySQL 兼容模式）。 */
class QuotaServiceTest {

    private JdbcTemplate jdbc;
    private QuotaService quota;
    private SettingsService settings;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:q" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE app_user (id BIGINT AUTO_INCREMENT PRIMARY KEY, cx_username VARCHAR(64), cx_name VARCHAR(64), quota INT DEFAULT 1, is_admin INT DEFAULT 0, task_window_hours INT DEFAULT 24, task_max_launches INT DEFAULT 0, task_max_courses INT DEFAULT 0)");
        jdbc.execute("CREATE TABLE task (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT, account VARCHAR(64), status VARCHAR(16), execution_id VARCHAR(64), started_at DATETIME, error_code VARCHAR(16), error_msg VARCHAR(512), finished_at DATETIME)");
        settings = new SettingsService(jdbc);
        quota = new QuotaService(jdbc, settings, new DataSourceTransactionManager(ds), 1);
        initQuotaTables();
        jdbc.update("INSERT INTO app_user(id,cx_username,cx_name,quota,is_admin) VALUES(1,'u1','用户1',1,1)");
        jdbc.update("INSERT INTO app_user(id,cx_username,cx_name,quota,is_admin) VALUES(2,'u2','用户2',1,0)");
        jdbc.update("INSERT INTO app_user(id,cx_username,cx_name,quota,is_admin) VALUES(3,'u3','用户3',1,0)");
    }

    /** 与生产 QuotaService.initSchema 相同的结构；用 H2 兼容写法单独建表，避免 DDL 方言差异掩盖业务测试。 */
    private void initQuotaTables() {
        jdbc.execute("CREATE TABLE redeem_card_batch (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(128) NOT NULL, card_type VARCHAR(16) NOT NULL, quota_amount INT NOT NULL, target_id VARCHAR(128) DEFAULT '', target_label VARCHAR(255) DEFAULT '', total_count INT NOT NULL, redeemed_count INT NOT NULL DEFAULT 0, status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE', expires_at DATETIME, created_by BIGINT, created_at DATETIME NOT NULL, bound_user_id BIGINT, bound_account VARCHAR(64) DEFAULT '', bound_all_users TINYINT DEFAULT 0, issued_at DATETIME, admin_deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE redeem_card (id BIGINT AUTO_INCREMENT PRIMARY KEY, batch_id BIGINT NOT NULL, card_type VARCHAR(16) NOT NULL, quota_amount INT NOT NULL, target_id VARCHAR(128) DEFAULT '', target_label VARCHAR(255) DEFAULT '', code_hash VARCHAR(64) NOT NULL UNIQUE, code_mask VARCHAR(40) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'UNUSED', expires_at DATETIME, created_at DATETIME NOT NULL, redeemed_at DATETIME, redeemed_by BIGINT, disabled_at DATETIME, disabled_by BIGINT, bound_user_id BIGINT, bound_account VARCHAR(64) DEFAULT '', bound_all_users TINYINT DEFAULT 0, issued_at DATETIME, user_hidden TINYINT DEFAULT 0, admin_deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE user_quota_grant (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, quota_type VARCHAR(16) NOT NULL, target_id VARCHAR(128) NOT NULL DEFAULT '', target_label VARCHAR(255) NOT NULL DEFAULT '', total_quota INT NOT NULL DEFAULT 0, used_quota INT NOT NULL DEFAULT 0, reserved_quota INT NOT NULL DEFAULT 0, source_card_id BIGINT, created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE user_quota_ledger (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, grant_id BIGINT, task_id BIGINT, execution_id VARCHAR(64), op_type VARCHAR(24) NOT NULL, delta INT NOT NULL, before_balance INT NOT NULL, after_balance INT NOT NULL, reason VARCHAR(255) DEFAULT '', admin_id BIGINT, created_at DATETIME NOT NULL, user_hidden TINYINT DEFAULT 0, admin_hidden TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE task_quota_usage (id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT NOT NULL, execution_id VARCHAR(64) NOT NULL, user_id BIGINT NOT NULL, quota_type VARCHAR(16) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'RESERVED', total_units INT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL, UNIQUE(task_id, execution_id))");
        jdbc.execute("CREATE TABLE task_quota_detail (id BIGINT AUTO_INCREMENT PRIMARY KEY, usage_id BIGINT NOT NULL, task_id BIGINT NOT NULL, execution_id VARCHAR(64) NOT NULL, user_id BIGINT NOT NULL, course_id VARCHAR(128) NOT NULL, modules VARCHAR(255) NOT NULL DEFAULT '', quota_type VARCHAR(16) NOT NULL, target_id VARCHAR(128) NOT NULL DEFAULT '', grant_id BIGINT NOT NULL, quantity INT NOT NULL DEFAULT 1, status VARCHAR(16) NOT NULL DEFAULT 'RESERVED', created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL)");
        jdbc.execute("CREATE TABLE task_launch (id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT NOT NULL, execution_id VARCHAR(64) NOT NULL, user_id BIGINT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'RESERVED', reserved_at DATETIME NOT NULL, confirmed_at DATETIME, released_at DATETIME, expires_at DATETIME NOT NULL, UNIQUE(task_id, execution_id))");
        jdbc.execute("CREATE TABLE quota_audit_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, admin_id BIGINT NOT NULL, action VARCHAR(48) NOT NULL, target_id BIGINT, detail VARCHAR(500) DEFAULT '', before_state VARCHAR(255) DEFAULT '', after_state VARCHAR(255) DEFAULT '', created_at DATETIME NOT NULL)");
    }

    private synchronized long taskRow(long userId, String courses, String... mods) {
        String ini = "[course]\ncourse_ids = " + courses + "\n[task]\n";
        for (String m : mods) ini += "do_" + m + " = true\n";
        jdbc.update("INSERT INTO task(user_id,account,status,execution_id) VALUES(?,?,?,?)", userId, "u", "PENDING", "e" + System.nanoTime());
        long id = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);
        TaskEntity t = new TaskEntity();
        t.setId(id);
        t.setUserId(userId);
        t.setStatus("PENDING");
        t.setConfigText(ini);
        t.setExecutionId(jdbc.queryForObject("SELECT execution_id FROM task WHERE id=?", String.class, id));
        pendingTask = t;
        return id;
    }

    private TaskEntity pendingTask;

    private TaskEntity newTask(long userId, String courses, String... mods) {
        long id = taskRow(userId, courses, mods);
        return pendingTask;
    }

    private void reserve(long userId, String courses, String... mods) {
        long id = taskRow(userId, courses, mods);
        quota.reserveForNewTask(pendingTask);
    }

    private String grant(long userId, String type, String target, int amount) {
        Map<String, Object> r = quota.adminGrant(1, userId, Map.of("quotaType", type, "targetId", target, "targetLabel", target, "amount", amount, "reason", "test"));
        return String.valueOf(r.get("grantId"));
    }

    private void enable() {
        quota.setSwitch(1, true);
    }

    private Map<String, Object> grantRow(long grantId) {
        return jdbc.queryForMap("SELECT * FROM user_quota_grant WHERE id=?", grantId);
    }

    private static int i(Object o) {
        return o == null ? 0 : ((Number) o).intValue();
    }

    // ------------------------------------------------------------ 卡密 ----
    @Test
    void cardRedeemGeneralCourseSectionAndSingleUse() {
        enable();
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 2, "name", "g", "cardType", "GENERAL", "quotaAmount", 10, "count", 1));
        String code = ((List<String>) bg.get("cards")).get(0);
        Map<String, Object> out = quota.redeem(2, code);
        assertEquals("GENERAL", out.get("quotaType"));
        assertEquals(10, out.get("quotaAmount"));
        // DB 不保存明文卡密
        String stored = jdbc.queryForObject("SELECT code_hash FROM redeem_card WHERE id=?", String.class, jdbc.queryForObject("SELECT MAX(id) FROM redeem_card", Long.class));
        assertNotEquals(code, stored);
        assertFalse(stored.contains(code));
        // 同一卡密重复兑换失败，额度不重复增加
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, code));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant WHERE user_id=2", Integer.class));
        // COURSE 与 SECTION
        String cc = ((List<String>) quota.createBatch(1, Map.of("userId", 2, "name", "c", "cardType", "COURSE", "quotaAmount", 1, "targetId", "course:eng:1", "count", 1)).get("cards")).get(0);
        Map<String, Object> cr = quota.redeem(2, cc);
        assertEquals("COURSE", cr.get("quotaType"));
        assertEquals("course:eng:1", cr.get("targetId"));
        String sc = ((List<String>) quota.createBatch(1, Map.of("userId", 2, "name", "s", "cardType", "SECTION", "quotaAmount", 5, "targetId", "video", "count", 1)).get("cards")).get(0);
        assertEquals("SECTION", quota.redeem(2, sc).get("quotaType"));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant WHERE user_id=2", Integer.class));
    }

    @Test
    void cardSwitchOffBlocksCreateAndRedeemButKeepsHistoryAndGrants() {
        enable();
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 2, "name", "g", "cardType", "GENERAL", "quotaAmount", 2, "count", 2));
        List<String> codes = (List<String>) bg.get("cards");
        quota.redeem(2, codes.get(0));
        quota.setSwitch(1, false);
        ResponseStatusException e1 = assertThrows(ResponseStatusException.class,
                () -> quota.createBatch(1, Map.of("userId", 2, "name", "g2", "cardType", "GENERAL", "quotaAmount", 1, "count", 1)));
        assertEquals(403, e1.getStatusCode().value());
        ResponseStatusException e2 = assertThrows(ResponseStatusException.class, () -> quota.redeem(2, codes.get(1)));
        assertEquals(403, e2.getStatusCode().value());
        // 历史批次/卡密仍可查
        assertFalse(quota.listBatches().isEmpty());
        assertEquals(2, quota.listCards(null, null, null).size());
        // 关闭开关后：额度校验/扣除全部暂停（即使该用户已有已发放额度），余额保留不动
        assertEquals(false, quota.me(2).get("quotaEnforced"));
        reserve(2, "courseA", "video");
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        long gidOff = jdbc.queryForObject("SELECT id FROM user_quota_grant WHERE user_id=2 AND quota_type='GENERAL'", Long.class);
        assertEquals(0, i(grantRow(gidOff).get("used_quota")), "关闭开关时不应扣除已有额度");
        assertEquals(0, i(grantRow(gidOff).get("reserved_quota")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_quota_detail WHERE task_id=?", Integer.class, pendingTask.getId()));
        // 重新开启后，之前保留的额度继续按规则校验与扣除
        quota.setSwitch(1, true);
        reserve(2, "courseA", "video");
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        assertEquals(1, i(grantRow(gidOff).get("used_quota")), "重新开启后额度恢复生效");
        // 审计日志记录了开关前后状态
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM quota_audit_log WHERE action='SWITCH'", Integer.class) >= 2);
    }

    @Test
    void disabledBatchAndCardAndExpiredAndBadFormat() {
        enable();
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 2, "name", "dis", "cardType", "GENERAL", "quotaAmount", 1, "count", 3));
        List<String> codes = (List<String>) bg.get("cards");
        long batchId = ((Number) bg.get("batchId")).longValue();
        long c1 = jdbc.queryForObject("SELECT id FROM redeem_card WHERE code_mask=?", Long.class, mask(codes.get(0)));
        quota.disableCard(1, c1);
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, codes.get(0)));
        quota.disableBatch(1, batchId);
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, codes.get(1)));
        // 签发时不能把有效期填成早于发卡时间；这里先正常签发再把某张卡的有效期改为过去，验证兑换时过期拦截
        ResponseStatusException pastExpiry = assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "exp-past", "cardType", "GENERAL", "quotaAmount", 1, "count", 1,
                "expiresAt", LocalDateTime.now().minusHours(1).withNano(0).toString())));
        assertEquals(400, pastExpiry.getStatusCode().value());
        Map<String, Object> bg2 = quota.createBatch(1, Map.of("userId", 2, "name", "exp", "cardType", "GENERAL", "quotaAmount", 1, "count", 1));
        String expCode = ((List<String>) bg2.get("cards")).get(0);
        jdbc.update("UPDATE redeem_card SET expires_at=? WHERE batch_id=?", Timestamp.valueOf(LocalDateTime.now().minusHours(1)), ((Number) bg2.get("batchId")).longValue());
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, expCode));
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, "bad"));
        assertThrows(ResponseStatusException.class, () -> quota.redeem(2, "SST-AAAA-BBBB-CCCC-DDDD-EEEE"));
        // 已兑换卡密不能被禁用
        Map<String, Object> bg3 = quota.createBatch(1, Map.of("userId", 2, "name", "ok", "cardType", "GENERAL", "quotaAmount", 1, "count", 1));
        String c3 = ((List<String>) bg3.get("cards")).get(0);
        quota.redeem(2, c3);
        long id3 = jdbc.queryForObject("SELECT MAX(id) FROM redeem_card", Long.class);
        assertThrows(ResponseStatusException.class, () -> quota.disableCard(1, id3));
    }

    private static String mask(String code) {
        String n = code.replace("-", "");
        return n.substring(0, 4) + "…" + n.substring(n.length() - 4);
    }

    @Test
    void concurrentRedeemSameCardOnlyOnce() throws Exception {
        enable();
        String code = ((List<String>) quota.createBatch(1, Map.of("userId", 2, "name", "race", "cardType", "GENERAL", "quotaAmount", 5, "count", 1)).get("cards")).get(0);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        Callable<Boolean> a = () -> { gate.await(); try { quota.redeem(2, code); return true; } catch (Exception e) { return false; } };
        Callable<Boolean> b = () -> { gate.await(); try { quota.redeem(2, code); return true; } catch (Exception e) { return false; } };
        Future<Boolean> fa = pool.submit(a), fb = pool.submit(b);
        gate.countDown();
        int ok = (fa.get() ? 1 : 0) + (fb.get() ? 1 : 0);
        pool.shutdown();
        assertEquals(1, ok, "同一卡密并发只能成功一次");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant WHERE quota_type='GENERAL'", Integer.class));
    }

    // ------------------------------------------------------------ 额度消费优先级与原子回退 ----
    @Test
    void sectionOnlyVideoAndBothSectionsConsume() {
        enable();
        long sv = Long.parseLong(grant(2, "SECTION", "video", 3));
        long sd = Long.parseLong(grant(2, "SECTION", "document", 2));
        reserve(2, "A", "video");
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        assertEquals(1, i(grantRow(sv).get("used_quota")));
        assertEquals(0, i(grantRow(sd).get("used_quota")));
        reserve(2, "A,B", "video", "document");
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        assertEquals(3, i(grantRow(sv).get("used_quota")));
        assertEquals(2, i(grantRow(sd).get("used_quota")));
        assertEquals("SECTION", jdbc.queryForObject("SELECT quota_type FROM task_quota_usage WHERE task_id=?", String.class, pendingTask.getId()));
    }

    @Test
    void sectionInsufficientFallsBackAtomicallyToCourseThenGeneral() {
        enable();
        long sv = Long.parseLong(grant(2, "SECTION", "video", 2));
        long sd = Long.parseLong(grant(2, "SECTION", "document", 1)); // 文档只有 1，不足 2 门
        long gc1 = Long.parseLong(grant(2, "COURSE", "A", 1));
        long gc2 = Long.parseLong(grant(2, "COURSE", "B", 1));
        reserve(2, "A,B", "video", "document");
        // 整案回退到 COURSE：视频/文档板块预占必须都是 0
        assertEquals(0, i(grantRow(sv).get("reserved_quota")));
        assertEquals(0, i(grantRow(sd).get("reserved_quota")));
        assertEquals(1, i(grantRow(gc1).get("reserved_quota")));
        assertEquals(1, i(grantRow(gc2).get("reserved_quota")));
        assertEquals("COURSE", jdbc.queryForObject("SELECT quota_type FROM task_quota_usage WHERE task_id=?", String.class, pendingTask.getId()));
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        assertEquals(1, i(grantRow(gc1).get("used_quota")));
        assertEquals(0, i(grantRow(sv).get("used_quota")));
        // 课程额度只有 A 有，缺 B → 回退 GENERAL；再下一个任务三种都不足则拒绝
        long gg = Long.parseLong(grant(2, "GENERAL", "", 2));
        reserve(2, "A,C", "video", "document");
        assertEquals("GENERAL", jdbc.queryForObject("SELECT quota_type FROM task_quota_usage WHERE task_id=?", String.class, pendingTask.getId()));
        assertEquals(2, i(grantRow(gg).get("reserved_quota")));
        assertEquals(0, i(grantRow(sv).get("used_quota")), "板块不能混扣");
    }

    @Test
    void allQuotaInsufficientRejectsAndRollsBackReservations() {
        enable();
        long gg = Long.parseLong(grant(2, "GENERAL", "", 1));
        assertThrows(ResponseStatusException.class, () -> reserve(2, "A,B", "video"));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")));
        assertEquals(0, i(grantRow(gg).get("used_quota")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_quota_detail WHERE user_id=2", Integer.class));
        // 并发两个任务只抢 1 个通用额度，只允许一个成功
        reserve(2, "A", "video");
        assertThrows(ResponseStatusException.class, () -> reserve(2, "B", "video"));
    }

    @Test
    void duplicateConfirmDoesNotDoubleChargeAndPreConfirmFailureReleases() {
        enable();
        long gg = Long.parseLong(grant(2, "GENERAL", "", 2));
        reserve(2, "A", "video");
        long tid = pendingTask.getId();
        String eid = pendingTask.getExecutionId();
        // 预占：未正式消耗
        assertEquals(1, i(grantRow(gg).get("reserved_quota")));
        assertEquals(0, i(grantRow(gg).get("used_quota")));
        assertTrue(quota.confirmTaskStarted(tid, eid));
        assertTrue(quota.confirmTaskStarted(tid, eid), "重复 TASK_STARTED 幂等");
        assertEquals(1, i(grantRow(gg).get("used_quota")));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")));
        assertEquals("CONFIRMED", jdbc.queryForObject("SELECT status FROM task_launch WHERE task_id=?", String.class, tid));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_ledger WHERE task_id=? AND op_type='CONSUME'", Integer.class, tid));
        // 启动前失败/取消：释放预占，不产 CONSUME，不计启动次数
        reserve(2, "B", "video");
        long tid2 = pendingTask.getId();
        String eid2 = pendingTask.getExecutionId();
        quota.releaseUnconfirmed(tid2, eid2, "python 启动前失败");
        assertEquals(1, i(grantRow(gg).get("used_quota")));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")));
        assertEquals("RELEASED", jdbc.queryForObject("SELECT status FROM task_launch WHERE task_id=?", String.class, tid2));
        assertEquals("RELEASED", jdbc.queryForObject("SELECT status FROM task_quota_detail WHERE task_id=?", String.class, tid2));
        // 释放后可再次预占
        reserve(2, "B", "video");
        assertEquals(1, i(grantRow(gg).get("reserved_quota")));
        // 确认后执行失败/取消不退款（再次 release 无效果）
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        quota.releaseUnconfirmed(pendingTask.getId(), pendingTask.getExecutionId(), "执行失败");
        assertEquals(2, i(grantRow(gg).get("used_quota")));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")), "已确认启动后不释放");
    }

    @Test
    void taskDetailRecordsCoursesModulesAndGrantIds() {
        enable();
        long gc = Long.parseLong(grant(2, "COURSE", "A", 1));
        reserve(2, "A", "video", "document");
        List<Map<String, Object>> d = quota.taskDetails(pendingTask.getId());
        assertEquals(1, d.size());
        assertEquals("A", d.get(0).get("courseId"));
        assertEquals("video,document", d.get(0).get("modules"));
        assertEquals("COURSE", d.get(0).get("quotaType"));
        assertEquals(gc, ((Number) d.get(0).get("grantId")).longValue());
        assertEquals("RESERVED", d.get(0).get("status"));
    }

    // ------------------------------------------------------------ 任务限制 ----
    @Test
    void launchWindowSlidingLimitsAndQueueNoConsume() {
        enable();
        long gg = Long.parseLong(grant(2, "GENERAL", "", 20));
        quota.setTaskLimits(1, 2, Map.of("windowHours", 24, "maxLaunches", 1, "maxCourses", 2));
        // 单次课程数限制
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> reserve(2, "A,B,C", "video"));
        assertEquals(400, e.getStatusCode().value());
        // 排队预占但未确认：不消耗正式次数，但占用名额防并发超发
        reserve(2, "A", "video");
        long t1 = pendingTask.getId();
        String e1 = pendingTask.getExecutionId();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2 AND status='CONFIRMED'", Integer.class));
        ResponseStatusException e2 = assertThrows(ResponseStatusException.class, () -> reserve(2, "B", "video"));
        assertEquals(429, e2.getStatusCode().value());
        // 确认后正式计数 1，仍不能再开
        assertTrue(quota.confirmTaskStarted(t1, e1));
        assertThrows(ResponseStatusException.class, () -> reserve(2, "B", "video"));
        // 管理员把窗口内确认记录推到 25 小时前（模拟超过窗口）→ 自动不再计入
        jdbc.update("UPDATE task_launch SET confirmed_at=? WHERE task_id=?", Timestamp.valueOf(LocalDateTime.now().minusHours(25)), t1);
        reserve(2, "B", "video");
        // 修改限制为 2 次但历史确认记录仍参与统计（旧确认虽超 24h 不计；加一条新窗口内历史记录验证保留）
        quota.releaseUnconfirmed(pendingTask.getId(), pendingTask.getExecutionId(), "test");
        jdbc.update("UPDATE task_launch SET confirmed_at=? WHERE task_id=?", Timestamp.valueOf(LocalDateTime.now().minusHours(1)), t1);
        quota.setTaskLimits(1, 2, Map.of("windowHours", 24, "maxLaunches", 2, "maxCourses", 2));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2 AND status='CONFIRMED' AND confirmed_at>=?", Integer.class, Timestamp.valueOf(LocalDateTime.now().minusHours(24))));
        reserve(2, "C", "video");
        assertTrue(quota.confirmTaskStarted(pendingTask.getId(), pendingTask.getExecutionId()));
        assertThrows(ResponseStatusException.class, () -> reserve(2, "D", "video"));
    }

    @Test
    void concurrentReserveCannotExceedLaunchLimit() throws Exception {
        enable();
        grant(2, "GENERAL", "", 20);
        quota.setTaskLimits(1, 2, Map.of("windowHours", 24, "maxLaunches", 2, "maxCourses", 3));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int k = 0; k < 6; k++) {
            final int idx = k;
            final TaskEntity task = newTask(2, "C" + idx, "video");
            fs.add(pool.submit(() -> {
                gate.await();
                try { quota.reserveForNewTask(task); return true; } catch (Exception e) { return false; }
            }));
        }
        gate.countDown();
        int ok = 0;
        for (Future<Boolean> f : fs) if (f.get()) ok++;
        pool.shutdown();
        assertEquals(2, ok, "并发预占最多只能成功两个启动名额");
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2 AND status='RESERVED'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_quota_usage WHERE user_id=2 AND status='CONSUMED'", Integer.class));
    }

    @Test
    void legacyUserCompatibilityAndAdminAdjustments() {
        // 默认卡密关闭且没额度：老用户仍可创建任务（不扣额度），限制默认不限
        reserve(2, "A,B,C", "video");
        TaskEntity t = pendingTask;
        assertTrue(quota.confirmTaskStarted(t.getId(), t.getExecutionId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_quota_detail WHERE user_id=2", Integer.class));
        // 管理调账：增加、扣减、退款都有独立流水
        Map<String, Object> g = quota.adminGrant(1, 2, Map.of("quotaType", "GENERAL", "amount", 5, "reason", "补偿"));
        long gid = ((Number) g.get("grantId")).longValue();
        quota.adminDeduct(1, 2, Map.of("grantId", gid, "amount", 2, "reason", "回收"));
        assertEquals(3, i(grantRow(gid).get("total_quota")));
        // 模拟一笔已消耗退款
        jdbc.update("UPDATE user_quota_grant SET used_quota=2 WHERE id=?", gid);
        quota.adminRefund(1, 2, Map.of("grantId", gid, "taskId", t.getId(), "amount", 1, "reason", "售后"));
        assertEquals(1, i(grantRow(gid).get("used_quota")));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_ledger WHERE grant_id=? AND op_type='ADMIN_DEDUCT'", Integer.class, gid));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_ledger WHERE grant_id=? AND op_type='REFUND'", Integer.class, gid));
        // 管理员调整限制不能清空历史启动记录
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2 AND status='CONFIRMED'", Integer.class);
        quota.setTaskLimits(1, 2, Map.of("windowHours", 12, "maxLaunches", 5, "maxCourses", 4));
        assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE user_id=2 AND status='CONFIRMED'", Integer.class));
    }

    @Test
    void concurrentReserveCannotOverspendQuota() throws Exception {
        enable();
        long gg = Long.parseLong(grant(2, "GENERAL", "", 1));
        ExecutorService pool = Executors.newFixedThreadPool(5);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int k = 0; k < 5; k++) {
            final int idx = k;
            final TaskEntity task = newTask(2, "C" + idx, "video");
            fs.add(pool.submit(() -> {
                gate.await();
                try { quota.reserveForNewTask(task); return true; } catch (Exception e) { return false; }
            }));
        }
        gate.countDown();
        int ok = 0;
        for (Future<Boolean> f : fs) if (f.get()) ok++;
        pool.shutdown();
        assertEquals(1, ok);
        assertEquals(1, i(grantRow(gg).get("reserved_quota")));
        assertEquals(0, i(grantRow(gg).get("used_quota")));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM task_quota_usage WHERE user_id=2 AND status='RESERVED'", Integer.class));
    }

    @Test
    void reconcileReleasesOrphanAndExpiredReservations() {
        enable();
        long gg = Long.parseLong(grant(2, "GENERAL", "", 2));
        quota.setTaskLimits(1, 2, Map.of("windowHours", 24, "maxLaunches", 1, "maxCourses", 2));
        reserve(2, "A", "video");
        long t1 = pendingTask.getId();
        // 模拟 Java 服务重启：PENDING 任务被其他逻辑终止，预占没人释放 → 对账回收
        jdbc.update("UPDATE task SET status='STOPPED' WHERE id=?", t1);
        quota.reconcileReservations();
        assertEquals("RELEASED", jdbc.queryForObject("SELECT status FROM task_launch WHERE task_id=?", String.class, t1));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")));
        // 重新预占后可再次成功；过期预占自动释放并把 PENDING 任务置 STOPPED
        reserve(2, "B", "video");
        long t2 = pendingTask.getId();
        assertEquals(1, i(grantRow(gg).get("reserved_quota")));
        jdbc.update("UPDATE task_launch SET expires_at=? WHERE task_id=?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)), t2);
        quota.reconcileReservations();
        assertEquals("RELEASED", jdbc.queryForObject("SELECT status FROM task_launch WHERE task_id=?", String.class, t2));
        assertEquals(0, i(grantRow(gg).get("reserved_quota")));
        assertEquals("STOPPED", jdbc.queryForObject("SELECT status FROM task WHERE id=?", String.class, t2));
    }

    @Test
    void legacyPendingTaskWithoutReservationStillConfirms() {
        jdbc.update("INSERT INTO task(user_id,account,status,execution_id) VALUES(2,'u','RUNNING','old-e1')");
        long tid = jdbc.queryForObject("SELECT MAX(id) FROM task", Long.class);
        assertTrue(quota.confirmTaskStarted(tid, "old-e1"));
        assertEquals("CONFIRMED", jdbc.queryForObject("SELECT status FROM task_launch WHERE task_id=?", String.class, tid));
        assertTrue(quota.confirmTaskStarted(tid, "old-e1"), "幂等");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM task_launch WHERE task_id=?", Integer.class, tid));
    }

    @Test
    void newlyIssuedCardIsBoundToUserAccountAndOnlyBoundUserCanRedeem() {
        enable();
        // 未绑定用户不能创建批次
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> quota.createBatch(1, Map.of("name", "nobind", "cardType", "GENERAL", "quotaAmount", 1, "count", 1)));
        assertEquals(400, missing.getStatusCode().value());
        // 正常签发：绑定用户 2，记录账号快照与发卡时间，原始卡密只在响应里
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 2, "name", "bound", "cardType", "GENERAL", "quotaAmount", 3, "count", 1));
        String code = ((List<String>) bg.get("cards")).get(0);
        assertEquals(2L, ((Number) bg.get("boundUserId")).longValue());
        assertEquals("u2", bg.get("boundAccount"));
        assertNotNull(bg.get("issuedAt"));
        Map<String, Object> cardRow = jdbc.queryForMap("SELECT * FROM redeem_card ORDER BY id DESC LIMIT 1");
        assertEquals(2L, ((Number) cardRow.get("bound_user_id")).longValue());
        assertEquals("u2", cardRow.get("bound_account"));
        assertNotNull(cardRow.get("issued_at"));
        // 其他用户拿到卡密也无法兑换，不增加任何额度
        ResponseStatusException other = assertThrows(ResponseStatusException.class, () -> quota.redeem(3, code));
        assertEquals(403, other.getStatusCode().value());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant WHERE user_id=3", Integer.class));
        assertEquals("UNUSED", jdbc.queryForObject("SELECT status FROM redeem_card ORDER BY id DESC LIMIT 1", String.class));
        // 绑定用户本人可以兑换
        Map<String, Object> ok = quota.redeem(2, code);
        assertEquals(3, ok.get("quotaAmount"));
        // 用户端兑换列表携带卡密ID、卡密额度、兑换时间
        Map<String, Object> me = quota.me(2);
        List<Map<String, Object>> reds = (List<Map<String, Object>>) me.get("redemptions");
        assertEquals(1, reds.size());
        assertEquals(((Number) cardRow.get("id")).longValue(), ((Number) reds.get(0).get("cardId")).longValue());
        assertEquals(3, reds.get(0).get("cardQuota"));
        assertNotNull(reds.get(0).get("redeemTime"));
    }

    @Test
    void cardTypeBreakdownValidatesCourseAndSectionTargets() {
        enable();
        // 板块额度只允许 video/document/quiz/homework 四个细分值
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "badsec", "cardType", "SECTION", "quotaAmount", 1, "targetId", "audio", "count", 1)));
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "nosec", "cardType", "SECTION", "quotaAmount", 1, "targetId", "", "count", 1)));
        // 指定课程额度必须给具体课程 stable key；通用额度不能带目标
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "nocourse", "cardType", "COURSE", "quotaAmount", 1, "count", 1)));
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "badgeneral", "cardType", "GENERAL", "quotaAmount", 1, "targetId", "video", "count", 1)));
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "badamount", "cardType", "GENERAL", "quotaAmount", 0, "count", 1)));
        // 指定课程额度固定 1 门，不能填写能刷几门课
        assertThrows(ResponseStatusException.class, () -> quota.createBatch(1, Map.of("userId", 2, "name", "course2", "cardType", "COURSE", "quotaAmount", 2, "targetId", "course:eng:1", "count", 1)));
        // 四个板块细分都能签发；未传显示名时后端补中文名
        for (String sec : List.of("video", "document", "quiz", "homework")) {
            Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 2, "name", "sec-" + sec, "cardType", "SECTION", "quotaAmount", 2, "targetId", sec, "count", 1));
            String code = ((List<String>) bg.get("cards")).get(0);
            Map<String, Object> out = quota.redeem(2, code);
            assertEquals("SECTION", out.get("quotaType"));
            assertEquals(sec, out.get("targetId"));
            assertEquals(2, out.get("quotaAmount"));
            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM redeem_card ORDER BY id DESC LIMIT 1");
            assertTrue(String.valueOf(row.get("target_label")).endsWith("额度"));
        }
        // 指定课程额度保存具体 course key 与名称
        Map<String, Object> bc = quota.createBatch(1, Map.of("userId", 2, "name", "eng", "cardType", "COURSE", "quotaAmount", 1, "targetId", "course:eng:1", "targetLabel", "大学英语", "count", 1));
        Map<String, Object> rc = quota.redeem(2, ((List<String>) bc.get("cards")).get(0));
        assertEquals("COURSE", rc.get("quotaType"));
        assertEquals("course:eng:1", rc.get("targetId"));
        assertEquals("大学英语", rc.get("targetLabel"));
    }

    @Test
    void allUsersCardCanBeRedeemedByAnyUserButOnlyOnce() {
        enable();
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 0, "name", "all-users", "cardType", "GENERAL", "quotaAmount", 2, "count", 1));
        assertTrue((Boolean) bg.get("boundAllUsers"));
        assertNull(bg.get("boundUserId"));
        assertEquals("", bg.get("boundAccount"));
        long batchId = ((Number) bg.get("batchId")).longValue();
        String code = ((List<String>) bg.get("cards")).get(0);
        Map<String, Object> first = quota.redeem(2, code);
        assertEquals(2, first.get("quotaAmount"));
        // 已被用户 A 兑换：立即失效，用户 B/C 都不能再兑换
        ResponseStatusException second = assertThrows(ResponseStatusException.class, () -> quota.redeem(3, code));
        assertEquals(409, second.getStatusCode().value());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant WHERE user_id=3", Integer.class));
        assertEquals("REDEEMED", jdbc.queryForObject("SELECT status FROM redeem_card WHERE batch_id=?", String.class, batchId));
        assertEquals(2L, ((Number) jdbc.queryForObject("SELECT redeemed_by FROM redeem_card WHERE batch_id=?", Long.class, batchId)).longValue());
        List<Map<String, Object>> cards = quota.listCards(batchId, null, null);
        assertTrue((Boolean) cards.get(0).get("boundAllUsers"));
        // 全部用户的板块额度也可以签发与兑换
        Map<String, Object> bs = quota.createBatch(1, Map.of("userId", 0, "name", "all-sec", "cardType", "SECTION", "quotaAmount", 5, "targetId", "video", "count", 1));
        assertTrue((Boolean) bs.get("boundAllUsers"));
        Map<String, Object> sr = quota.redeem(3, ((List<String>) bs.get("cards")).get(0));
        assertEquals("SECTION", sr.get("quotaType"));
        assertEquals("video", sr.get("targetId"));
        // 指定课程额度必须选具体用户，不能选择全部用户
        ResponseStatusException courseAll = assertThrows(ResponseStatusException.class,
                () -> quota.createBatch(1, Map.of("userId", 0, "name", "all-course", "cardType", "COURSE", "quotaAmount", 1, "targetId", "course:eng:1", "count", 1)));
        assertEquals(400, courseAll.getStatusCode().value());
    }

    @Test
    void allUsersCardConcurrentRedeemByDifferentUsersOnlyOneSucceeds() throws Exception {
        enable();
        String code = ((List<String>) quota.createBatch(1, Map.of("userId", 0, "name", "all-race", "cardType", "GENERAL", "quotaAmount", 3, "count", 1)).get("cards")).get(0);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        Callable<Boolean> a = () -> { gate.await(); try { quota.redeem(2, code); return true; } catch (Exception e) { return false; } };
        Callable<Boolean> b = () -> { gate.await(); try { quota.redeem(3, code); return true; } catch (Exception e) { return false; } };
        Future<Boolean> fa = pool.submit(a), fb = pool.submit(b);
        gate.countDown();
        int ok = (fa.get() ? 1 : 0) + (fb.get() ? 1 : 0);
        pool.shutdown();
        assertEquals(1, ok, "全部用户卡密并发兑换也只能成功一次");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM redeem_card WHERE status='REDEEMED'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_grant", Integer.class));
    }

    @Test
    void listDeletionRulesProtectAccountingAndAllowSafeCleanup() {
        enable();
        Map<String, Object> bg = quota.createBatch(1, Map.of("userId", 0, "name", "del", "cardType", "GENERAL", "quotaAmount", 3, "count", 2));
        long batchId = ((Number) bg.get("batchId")).longValue();
        List<String> codes = (List<String>) bg.get("cards");
        Map<String, Object> first = quota.redeem(2, codes.get(0));
        long redeemedCardId = jdbc.queryForObject("SELECT id FROM redeem_card WHERE code_mask=?", Long.class, mask(codes.get(0)));
        long unusedCardId = jdbc.queryForObject("SELECT id FROM redeem_card WHERE code_mask=?", Long.class, mask(codes.get(1)));
        // 已兑换卡密/含已兑换卡密的批次：从管理员列表软删除隐藏，但数据库账目/状态/用户记录保留
        assertTrue(quota.listCards(batchId, null, null).stream().anyMatch(c -> "REDEEMED".equals(c.get("status"))));
        quota.deleteCard(1, redeemedCardId);
        assertEquals("REDEEMED", jdbc.queryForObject("SELECT status FROM redeem_card WHERE id=?", String.class, redeemedCardId));
        assertEquals(1, jdbc.queryForObject("SELECT admin_deleted FROM redeem_card WHERE id=?", Integer.class, redeemedCardId));
        assertTrue(quota.listCards(batchId, null, null).stream().noneMatch(c -> "REDEEMED".equals(c.get("status"))));
        // 未兑换卡密可物理删除
        quota.deleteCard(1, unusedCardId);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM redeem_card WHERE batch_id=?", Integer.class, batchId));
        quota.deleteBatch(1, batchId);
        assertEquals(1, jdbc.queryForObject("SELECT admin_deleted FROM redeem_card_batch WHERE id=?", Integer.class, batchId));
        assertTrue(quota.listBatches().stream().noneMatch(x -> ((Number) x.get("id")).longValue() == batchId));
        // 用户仍能看到自己的兑换记录并可单侧隐藏；隐藏后数据库依然保留
        assertEquals(1, ((List<?>) quota.me(2).get("redemptions")).size());
        quota.hideUserRedemption(2, redeemedCardId);
        assertEquals(0, ((List<?>) quota.me(2).get("redemptions")).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM redeem_card WHERE id=? AND status='REDEEMED'", Integer.class, redeemedCardId));
        // 一键删除：新批次（无兑换）可物理清空；已兑换批次仅隐藏
        Map<String, Object> bg2 = quota.createBatch(1, Map.of("userId", 0, "name", "bulk", "cardType", "GENERAL", "quotaAmount", 1, "count", 2));
        long bid2 = ((Number) bg2.get("batchId")).longValue();
        assertEquals(2, ((Number) quota.deleteAllCards(1, bid2, null, null).get("deletedCards")).intValue());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM redeem_card WHERE batch_id=?", Integer.class, bid2));
        assertEquals(1, ((Number) quota.deleteAllBatches(1).get("deletedBatches")).intValue());
        assertTrue(quota.listBatches().isEmpty());
        // 未使用授权可软删除；已使用授权拒绝删除
        Map<String, Object> g1 = quota.adminGrant(1, 2, Map.of("quotaType", "GENERAL", "amount", 1, "reason", "test-del"));
        long gid1 = ((Number) g1.get("grantId")).longValue();
        quota.deleteGrant(1, gid1);
        assertTrue(((List<?>) quota.adminUserQuota(2).get("grants")).stream().noneMatch(x -> ((Number) ((Map<?, ?>) x).get("id")).longValue() == gid1));
        Map<String, Object> g3 = quota.adminGrant(1, 3, Map.of("quotaType", "GENERAL", "amount", 2, "reason", "test-use"));
        long gid3 = ((Number) g3.get("grantId")).longValue();
        reserve(3, "A", "video");
        long t1 = pendingTask.getId();
        assertTrue(quota.confirmTaskStarted(t1, pendingTask.getExecutionId()));
        assertThrows(ResponseStatusException.class, () -> quota.deleteGrant(1, gid3));
        // 已确认启动记录不可删除；已释放预占可删除
        Map<String, Object> launch1 = ((List<Map<String, Object>>) quota.adminUserQuota(3).get("recentLaunches")).get(0);
        assertThrows(ResponseStatusException.class, () -> quota.deleteLaunch(1, ((Number) launch1.get("id")).longValue()));
        reserve(3, "B", "video");
        long t2 = pendingTask.getId();
        quota.releaseUnconfirmed(t2, pendingTask.getExecutionId(), "test-release");
        Map<String, Object> released = ((List<Map<String, Object>>) quota.adminUserQuota(3).get("recentLaunches")).stream()
                .filter(x -> "RELEASED".equals(x.get("status"))).findFirst().orElseThrow();
        quota.deleteLaunch(1, ((Number) released.get("id")).longValue());
        assertTrue(((List<Map<String, Object>>) quota.adminUserQuota(3).get("recentLaunches")).stream().noneMatch(x -> "RELEASED".equals(x.get("status"))));
        // 流水隐藏：用户隐藏仅自己看不到，管理员隐藏仅管理端看不到
        long ledgerId = jdbc.queryForObject("SELECT MAX(id) FROM user_quota_ledger WHERE user_id=2", Long.class);
        quota.hideAdminLedger(1, ledgerId);
        assertTrue(((List<Map<String, Object>>) quota.adminUserQuota(2).get("ledger")).stream().noneMatch(x -> ((Number) x.get("id")).longValue() == ledgerId));
        assertTrue(((List<Map<String, Object>>) quota.me(2).get("ledger")).stream().anyMatch(x -> ((Number) x.get("id")).longValue() == ledgerId));
        quota.hideUserLedger(2, ledgerId);
        assertTrue(((List<Map<String, Object>>) quota.me(2).get("ledger")).stream().noneMatch(x -> ((Number) x.get("id")).longValue() == ledgerId));
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM user_quota_ledger WHERE id=?", Integer.class, ledgerId) == 1, "隐藏不物理删除流水");
    }

    @Test
    void rejectsFractionalAndNonNumericQuotaInputs() {
        enable();
        assertThrows(ResponseStatusException.class, () -> quota.adminGrant(1, 2,
                Map.of("quotaType", "GENERAL", "amount", 1.9, "reason", "fractional-test")));
        assertThrows(ResponseStatusException.class, () -> quota.adminGrant(1, 2,
                Map.of("quotaType", "GENERAL", "amount", "abc", "reason", "nonnumeric-test")));
        assertThrows(ResponseStatusException.class, () -> quota.setTaskLimits(1, 2,
                Map.of("windowHours", 24, "maxLaunches", "abc", "maxCourses", 2)));
        assertThrows(ResponseStatusException.class, () -> quota.setTaskLimits(1, 2,
                Map.of("windowHours", 24, "maxLaunches", 1.5, "maxCourses", 2)));
    }
}
