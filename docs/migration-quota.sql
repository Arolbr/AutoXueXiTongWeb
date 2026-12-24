-- AutoXueXiTongWeb 卡密与额度系统升级脚本（MySQL 8，可重复执行；不删除任何旧数据）
-- 旧字段 app_user.quota 的含义保持不变：最大同时活跃任务数（并发槽）。
-- 新增字段默认值：窗口 24h，最大启动次数 0（不限制）、最大课程数 0（不限制），老用户行为兼容。
USE superstar;

DROP PROCEDURE IF EXISTS sx_add_col;
DELIMITER $$
CREATE PROCEDURE sx_add_col(IN tbl VARCHAR(64), IN col VARCHAR(64), IN ddl TEXT)
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = tbl AND COLUMN_NAME = col) THEN
    SET @sx_sql = ddl;
    PREPARE sx_stmt FROM @sx_sql;
    EXECUTE sx_stmt;
    DEALLOCATE PREPARE sx_stmt;
  END IF;
END$$
DELIMITER ;

CALL sx_add_col('app_user', 'task_window_hours', 'ALTER TABLE app_user ADD COLUMN task_window_hours INT NOT NULL DEFAULT 24 COMMENT ''任务启动次数滑动窗口（小时）''');
CALL sx_add_col('app_user', 'task_max_launches', 'ALTER TABLE app_user ADD COLUMN task_max_launches INT NOT NULL DEFAULT 0 COMMENT ''窗口内最大启动次数，0=不限''');
CALL sx_add_col('app_user', 'task_max_courses', 'ALTER TABLE app_user ADD COLUMN task_max_courses INT NOT NULL DEFAULT 0 COMMENT ''单次最大课程数，0=不限''');
CALL sx_add_col('task', 'execution_id', 'ALTER TABLE task ADD COLUMN execution_id VARCHAR(64) NULL COMMENT ''执行实例唯一标识（额度确认幂等键）''');
CALL sx_add_col('task', 'started_at', 'ALTER TABLE task ADD COLUMN started_at DATETIME NULL COMMENT ''Python Core 确认 TASK_STARTED 的时间''');
CALL sx_add_col('redeem_card_batch', 'bound_user_id', 'ALTER TABLE redeem_card_batch ADD COLUMN bound_user_id BIGINT NULL COMMENT ''绑定用户 ID''');
CALL sx_add_col('redeem_card_batch', 'bound_account', 'ALTER TABLE redeem_card_batch ADD COLUMN bound_account VARCHAR(64) NOT NULL DEFAULT '''' COMMENT ''绑定用户账号快照''');
CALL sx_add_col('redeem_card_batch', 'bound_all_users', 'ALTER TABLE redeem_card_batch ADD COLUMN bound_all_users TINYINT NOT NULL DEFAULT 0 COMMENT ''1=全部用户可兑换''');
CALL sx_add_col('redeem_card_batch', 'issued_at', 'ALTER TABLE redeem_card_batch ADD COLUMN issued_at DATETIME NULL COMMENT ''发卡时间''');
CALL sx_add_col('redeem_card', 'bound_user_id', 'ALTER TABLE redeem_card ADD COLUMN bound_user_id BIGINT NULL COMMENT ''绑定用户 ID''');
CALL sx_add_col('redeem_card', 'bound_account', 'ALTER TABLE redeem_card ADD COLUMN bound_account VARCHAR(64) NOT NULL DEFAULT '''' COMMENT ''绑定用户账号快照''');
CALL sx_add_col('redeem_card', 'bound_all_users', 'ALTER TABLE redeem_card ADD COLUMN bound_all_users TINYINT NOT NULL DEFAULT 0 COMMENT ''1=全部用户可兑换''');
CALL sx_add_col('redeem_card', 'issued_at', 'ALTER TABLE redeem_card ADD COLUMN issued_at DATETIME NULL COMMENT ''发卡时间''');
UPDATE redeem_card_batch SET issued_at=created_at WHERE issued_at IS NULL;
UPDATE redeem_card SET issued_at=created_at WHERE issued_at IS NULL;
CALL sx_add_col('task', 'user_deleted', 'ALTER TABLE task ADD COLUMN user_deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''用户端已删除''');
CALL sx_add_col('task', 'admin_deleted', 'ALTER TABLE task ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''管理员端已删除''');
CALL sx_add_col('redeem_card', 'user_hidden', 'ALTER TABLE redeem_card ADD COLUMN user_hidden TINYINT NOT NULL DEFAULT 0 COMMENT ''用户隐藏自己的兑换记录''');
CALL sx_add_col('redeem_card_batch', 'admin_deleted', 'ALTER TABLE redeem_card_batch ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''管理员软删除隐藏''');
CALL sx_add_col('redeem_card', 'admin_deleted', 'ALTER TABLE redeem_card ADD COLUMN admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''管理员软删除隐藏''');
CALL sx_add_col('user_quota_grant', 'deleted', 'ALTER TABLE user_quota_grant ADD COLUMN deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''管理员软删除未使用授权''');
CALL sx_add_col('user_quota_ledger', 'user_hidden', 'ALTER TABLE user_quota_ledger ADD COLUMN user_hidden TINYINT NOT NULL DEFAULT 0 COMMENT ''用户隐藏自己的流水''');
CALL sx_add_col('user_quota_ledger', 'admin_hidden', 'ALTER TABLE user_quota_ledger ADD COLUMN admin_hidden TINYINT NOT NULL DEFAULT 0 COMMENT ''管理员隐藏流水''');
DROP PROCEDURE IF EXISTS sx_add_col;

-- execution_id 唯一索引（可重复执行）
DROP PROCEDURE IF EXISTS sx_add_idx;
DELIMITER $$
CREATE PROCEDURE sx_add_idx(IN tbl VARCHAR(64), IN idx VARCHAR(64), IN ddl TEXT)
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = tbl AND INDEX_NAME = idx) THEN
    SET @sx_sql = ddl;
    PREPARE sx_stmt FROM @sx_sql;
    EXECUTE sx_stmt;
    DEALLOCATE PREPARE sx_stmt;
  END IF;
END$$
DELIMITER ;
CALL sx_add_idx('task', 'uk_task_execution', 'ALTER TABLE task ADD UNIQUE KEY uk_task_execution (execution_id)');
DROP PROCEDURE IF EXISTS sx_add_idx;

CREATE TABLE IF NOT EXISTS redeem_card_batch (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(128) NOT NULL,
  card_type VARCHAR(16) NOT NULL,
  quota_amount INT NOT NULL,
  target_id VARCHAR(128) DEFAULT '',
  target_label VARCHAR(255) DEFAULT '',
  total_count INT NOT NULL,
  redeemed_count INT NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  expires_at DATETIME NULL,
  bound_user_id BIGINT NULL,
  bound_account VARCHAR(64) NOT NULL DEFAULT '',
  bound_all_users TINYINT NOT NULL DEFAULT 0,
  issued_at DATETIME NULL,
  admin_deleted TINYINT NOT NULL DEFAULT 0,
  created_by BIGINT NULL,
  created_at DATETIME NOT NULL,
  KEY idx_batch_created(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS redeem_card (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id BIGINT NOT NULL,
  card_type VARCHAR(16) NOT NULL,
  quota_amount INT NOT NULL,
  target_id VARCHAR(128) DEFAULT '',
  target_label VARCHAR(255) DEFAULT '',
  code_hash CHAR(64) NOT NULL,
  code_mask VARCHAR(40) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'UNUSED',
  expires_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  bound_user_id BIGINT NULL,
  bound_account VARCHAR(64) NOT NULL DEFAULT '',
  bound_all_users TINYINT NOT NULL DEFAULT 0,
  issued_at DATETIME NULL,
  user_hidden TINYINT NOT NULL DEFAULT 0,
  admin_deleted TINYINT NOT NULL DEFAULT 0,
  redeemed_at DATETIME NULL,
  redeemed_by BIGINT NULL,
  disabled_at DATETIME NULL,
  disabled_by BIGINT NULL,
  UNIQUE KEY uk_card_hash(code_hash),
  KEY idx_card_batch(batch_id),
  KEY idx_card_redeemed(redeemed_by)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_quota_grant (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  quota_type VARCHAR(16) NOT NULL,
  target_id VARCHAR(128) NOT NULL DEFAULT '',
  target_label VARCHAR(255) NOT NULL DEFAULT '',
  total_quota INT NOT NULL DEFAULT 0,
  used_quota INT NOT NULL DEFAULT 0,
  reserved_quota INT NOT NULL DEFAULT 0,
  source_card_id BIGINT NULL,
  deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  KEY idx_grant_user(user_id, quota_type, target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_quota_ledger (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  grant_id BIGINT NULL,
  task_id BIGINT NULL,
  execution_id VARCHAR(64) NULL,
  op_type VARCHAR(24) NOT NULL,
  delta INT NOT NULL,
  before_balance INT NOT NULL,
  after_balance INT NOT NULL,
  reason VARCHAR(255) DEFAULT '',
  admin_id BIGINT NULL,
  user_hidden TINYINT NOT NULL DEFAULT 0,
  admin_hidden TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  KEY idx_ledger_user(user_id, id),
  KEY idx_ledger_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_quota_usage (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id BIGINT NOT NULL,
  execution_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  quota_type VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',
  total_units INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  UNIQUE KEY uk_usage_task_exec(task_id, execution_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_quota_detail (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  usage_id BIGINT NOT NULL,
  task_id BIGINT NOT NULL,
  execution_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  course_id VARCHAR(128) NOT NULL,
  modules VARCHAR(255) NOT NULL DEFAULT '',
  quota_type VARCHAR(16) NOT NULL,
  target_id VARCHAR(128) NOT NULL DEFAULT '',
  grant_id BIGINT NOT NULL,
  quantity INT NOT NULL DEFAULT 1,
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  KEY idx_detail_task(task_id, execution_id),
  KEY idx_detail_grant(grant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_launch (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id BIGINT NOT NULL,
  execution_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED',
  reserved_at DATETIME NOT NULL,
  confirmed_at DATETIME NULL,
  released_at DATETIME NULL,
  expires_at DATETIME NOT NULL,
  UNIQUE KEY uk_launch_task_exec(task_id, execution_id),
  KEY idx_launch_user(user_id, status, confirmed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS quota_audit_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  admin_id BIGINT NOT NULL,
  action VARCHAR(48) NOT NULL,
  target_id BIGINT NULL,
  detail VARCHAR(500) DEFAULT '',
  before_state VARCHAR(255) DEFAULT '',
  after_state VARCHAR(255) DEFAULT '',
  created_at DATETIME NOT NULL,
  KEY idx_audit_time(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO sys_setting(`key`,`value`,`label`,`type`) VALUES('redeem_system_enabled','0','卡密系统启用状态','boolean');
