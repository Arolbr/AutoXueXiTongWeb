@echo off
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0join-and-extract.ps1"
if errorlevel 1 pause
