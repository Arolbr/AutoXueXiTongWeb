@echo off
chcp 65001 >nul
setlocal

set MYSQL_BIN=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe
set MYSQL_PWD=
if not exist "%MYSQL_BIN%" (
  echo 找不到 mysql.exe，请把 MYSQL_BIN 改成你的安装路径
  pause & exit /b 1
)

set /p ROOTPW=请输入 MySQL root 密码: 

echo.
echo [1/3] 建库 superstar ...
"%MYSQL_BIN%" -u root -p%ROOTPW% -e "CREATE DATABASE IF NOT EXISTS superstar DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_general_ci;"
if errorlevel 1 goto fail

echo [2/3] 建用户 superstar / superstar ...
"%MYSQL_BIN%" -u root -p%ROOTPW% -e "CREATE USER IF NOT EXISTS 'superstar'@'localhost' IDENTIFIED BY 'superstar';"
if errorlevel 1 goto fail
"%MYSQL_BIN%" -u root -p%ROOTPW% -e "GRANT ALL PRIVILEGES ON superstar.* TO 'superstar'@'localhost'; FLUSH PRIVILEGES;"
if errorlevel 1 goto fail

echo [3/3] 建表 ...
"%MYSQL_BIN%" -u root -p%ROOTPW% superstar < "%~dp0backend\src\main\resources\schema-mysql.sql"
if errorlevel 1 goto fail

echo.
echo 完成。现在可以启动后端：
echo   cd backend ^&^& mvn spring-boot:run
pause & exit /b 0

:fail
echo.
echo 失败，请检查 root 密码是否正确。
pause & exit /b 1
