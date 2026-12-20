@echo off
title Noor Quran TV - Pendrive maker
echo.
echo   Noor Quran TV - Pendrive maker
echo   ------------------------------
echo   Plug in the pendrive, then follow the questions.
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Make-USB.ps1"
echo.
pause
