@echo off
setlocal
title Steve - Qwen 3.5 4B
cd /d "%~dp0"
".venv\Scripts\python.exe" -u "steve-client\enable_qwen.py"
if errorlevel 1 echo Setup did not finish. See the message above.
pause
