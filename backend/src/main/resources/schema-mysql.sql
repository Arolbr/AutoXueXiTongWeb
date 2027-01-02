CREATE DATABASE IF NOT EXISTS superstar DEFAULT CHARSET utf8mb4;
USE superstar;

CREATE TABLE IF NOT EXISTS task (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT,
  account VARCHAR(64) COMMENT '学习通账号',
  config_text LONGTEXT COMMENT '本轮使用的 ini 快照',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/DONE/FAILED/STOPPED',
  proxy VARCHAR(128) COMMENT '分配到的代理',
  pid BIGINT COMMENT 'python 子进程 pid',
  retry_count INT DEFAULT 0,
  priority INT DEFAULT 0,
  priority_changed_at DATETIME,
  error_code VARCHAR(16),
  error_msg VARCHAR(512),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  finished_at DATETIME,
  execution_id VARCHAR(64) NULL COMMENT '执行实例唯一标识（额度确认幂等键）',
  started_at DATETIME NULL COMMENT 'Python Core 确认 TASK_STARTED 的时间',
  user_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '用户端已删除（仅隐藏用户列表）',
  admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '管理员端已删除（仅隐藏管理员列表）',
  UNIQUE KEY uk_task_execution (execution_id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id BIGINT NOT NULL,
  seq INT NOT NULL,
  type VARCHAR(24) NOT NULL,
  payload LONGTEXT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_task (task_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ip_node (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  endpoint VARCHAR(128) NOT NULL,
  provider VARCHAR(32) DEFAULT 'vps',
  state VARCHAR(16) NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE/LEASED/COOLING/DEAD',
  leased_by BIGINT,
  lease_expire_at DATETIME,
  strike INT DEFAULT 0,
  last_captcha_at DATETIME,
  tasks INT DEFAULT 0,
  captchas INT DEFAULT 0,
  fails INT DEFAULT 0,
  seconds_total BIGINT DEFAULT 0,
  last_used_at DATETIME,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_endpoint (endpoint),
  KEY idx_state (state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS app_config (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  scope VARCHAR(64) NOT NULL,
  content LONGTEXT,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS app_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  cx_username VARCHAR(64) NOT NULL,
  cx_name VARCHAR(64),
  cx_uid VARCHAR(32),
  token VARCHAR(64),
  device_id VARCHAR(64),
  face_y4m VARCHAR(255),
  admin_token VARCHAR(64),
  token_expires_at TIMESTAMP NULL,
  admin_token_expires_at TIMESTAMP NULL,
  cx_cookies LONGTEXT,
  quota INT DEFAULT 1,
  is_admin INT DEFAULT 0,
  banned INT DEFAULT 0,
  ban_flags VARCHAR(255),
  task_window_hours INT NOT NULL DEFAULT 24 COMMENT '任务启动次数滑动窗口（小时）',
  task_max_launches INT NOT NULL DEFAULT 0 COMMENT '窗口内最大启动次数，0=不限（老用户兼容）',
  task_max_courses INT NOT NULL DEFAULT 0 COMMENT '单次最大课程数，0=不限（老用户兼容）',
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  last_login_at TIMESTAMP
);

-- 多类型卡密与统一额度体系 ----------------------------------------------------
CREATE TABLE IF NOT EXISTS redeem_card_batch (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(128) NOT NULL,
  card_type VARCHAR(16) NOT NULL COMMENT 'GENERAL/COURSE/SECTION',
  quota_amount INT NOT NULL,
  target_id VARCHAR(128) DEFAULT '',
  target_label VARCHAR(255) DEFAULT '',
  total_count INT NOT NULL,
  redeemed_count INT NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/VOIDED',
  expires_at DATETIME NULL,
  bound_user_id BIGINT NULL COMMENT '绑定用户 ID',
  bound_account VARCHAR(64) NOT NULL DEFAULT '' COMMENT '绑定用户账号快照',
  bound_all_users TINYINT NOT NULL DEFAULT 0 COMMENT '1=全部用户可兑换（每张仍只能兑换一次）',
  issued_at DATETIME NULL COMMENT '发卡时间',
  admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '管理员软删除隐藏（账目保留）',
  created_by BIGINT NULL,
  created_at DATETIME NOT NULL,
  KEY idx_batch_created(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS app_contact_qr (
  id TINYINT NOT NULL PRIMARY KEY,
  mime VARCHAR(32) NOT NULL,
  image LONGBLOB NOT NULL,
  size INT NOT NULL,
  updated_at DATETIME NOT NULL,
  updated_by BIGINT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS redeem_card (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id BIGINT NOT NULL,
  card_type VARCHAR(16) NOT NULL,
  quota_amount INT NOT NULL,
  target_id VARCHAR(128) DEFAULT '',
  target_label VARCHAR(255) DEFAULT '',
  code_hash CHAR(64) NOT NULL COMMENT '卡密规范化后的 SHA-256 摘要，不保存明文',
  code_mask VARCHAR(40) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED/REDEEMED/DISABLED',
  expires_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  bound_user_id BIGINT NULL COMMENT '绑定用户 ID',
  bound_account VARCHAR(64) NOT NULL DEFAULT '' COMMENT '绑定用户账号快照',
  bound_all_users TINYINT NOT NULL DEFAULT 0 COMMENT '1=全部用户可兑换（每张仍只能兑换一次）',
  issued_at DATETIME NULL COMMENT '发卡时间',
  user_hidden TINYINT NOT NULL DEFAULT 0 COMMENT '用户从自己的兑换列表隐藏',
  admin_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '管理员软删除隐藏（账目保留）',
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
  quota_type VARCHAR(16) NOT NULL COMMENT 'GENERAL/COURSE/SECTION',
  target_id VARCHAR(128) NOT NULL DEFAULT '',
  target_label VARCHAR(255) NOT NULL DEFAULT '',
  total_quota INT NOT NULL DEFAULT 0,
  used_quota INT NOT NULL DEFAULT 0,
  reserved_quota INT NOT NULL DEFAULT 0,
  source_card_id BIGINT NULL,
  deleted TINYINT NOT NULL DEFAULT 0 COMMENT '管理员删除的未使用授权（软删除）',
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
  op_type VARCHAR(24) NOT NULL COMMENT 'GRANT/RESERVE/CONSUME/RELEASE/REFUND/ADMIN_GRANT/ADMIN_DEDUCT',
  delta INT NOT NULL,
  before_balance INT NOT NULL,
  after_balance INT NOT NULL,
  reason VARCHAR(255) DEFAULT '',
  admin_id BIGINT NULL,
  user_hidden TINYINT NOT NULL DEFAULT 0 COMMENT '用户从自己的流水列表隐藏',
  admin_hidden TINYINT NOT NULL DEFAULT 0 COMMENT '管理员从管理列表隐藏',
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
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED' COMMENT 'RESERVED/CONSUMED/RELEASED',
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
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED' COMMENT 'RESERVED/CONSUMED/RELEASED/REFUNDED',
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
  status VARCHAR(16) NOT NULL DEFAULT 'RESERVED' COMMENT 'RESERVED/CONFIRMED/RELEASED',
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
