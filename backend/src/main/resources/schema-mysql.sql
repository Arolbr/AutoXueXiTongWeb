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
  cx_cookies LONGTEXT,
  quota INT DEFAULT 1,
  is_admin INT DEFAULT 0,
  banned INT DEFAULT 0,
  ban_flags VARCHAR(255),
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  last_login_at TIMESTAMP
);
