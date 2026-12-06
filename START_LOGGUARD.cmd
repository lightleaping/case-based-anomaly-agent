@echo off
setlocal
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start-logguard.ps1"
if errorlevel 1 (
  echo.
  echo LogGuard failed to start. Review the message above.
  pause
)

