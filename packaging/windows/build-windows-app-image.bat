@echo off
setlocal
powershell -ExecutionPolicy Bypass -File "%~dp0build-windows-app-image.ps1"
if errorlevel 1 exit /b %errorlevel%
endlocal
