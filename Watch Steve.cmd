@echo off
cd /d "%~dp0"
title Watch Steve
echo Starting a private local world and a Minecraft window. This may take a minute.
echo Steve plays for five minutes after spawning. Close Minecraft to finish early.
".venv\Scripts\python.exe" -u "steve-client\window_demo.py"
if errorlevel 1 pause
