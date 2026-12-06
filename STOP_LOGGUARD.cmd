@echo off
setlocal
cd /d "%~dp0"
docker compose -p logguard down
if errorlevel 1 pause

