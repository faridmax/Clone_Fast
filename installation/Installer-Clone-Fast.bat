@echo off
rem Double-cliquez sur ce fichier pour installer Clone Fast sur un téléphone branché en USB.
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Installer-Clone-Fast.ps1" %*
echo.
pause
