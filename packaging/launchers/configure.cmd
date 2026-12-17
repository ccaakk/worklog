@echo off
cd /d "%~dp0"
"%~dp0runtime\node\node.exe" "%~dp0tools\launcher.mjs" configure
if errorlevel 1 pause
