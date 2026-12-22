@echo off
chcp 65001 >nul
cd /d "%~dp0"
where mysql >nul 2>nul || (echo 未找到 mysql 命令，请把 MySQL bin 目录加入 PATH & pause & exit /b 1)
mysql -u root -p < schema-mysql.sql
pause
