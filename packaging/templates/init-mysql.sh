#!/usr/bin/env bash
# 初始化数据库（Linux）
set -e
cd "$(dirname "$0")"
mysql -u root -p < schema-mysql.sql