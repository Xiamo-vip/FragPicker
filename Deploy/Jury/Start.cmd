@echo off
setlocal
cd /d "%~dp0"
set "PYTHONUTF8=1"
python -I launch.py %*
if errorlevel 1 (
  echo Check Python 3.11+, JAVA_HOME ^(JDK 21^), MySQL 8 bin in PATH and the included server.jar.
  pause
  exit /b 1
)
exit /b 0
