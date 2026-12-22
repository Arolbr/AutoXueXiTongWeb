@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build-release.ps1" %*
if errorlevel 1 (
  echo.
  echo [ERROR] Build failed, see message above.
  pause
  exit /b 1
)
echo.
pause
