@echo off
chcp 437 >nul
title NewFogL Sign Tool
setlocal

set "SCRIPT=%~dp0tools\sign.ps1"

if not exist "%SCRIPT%" (
    echo [ERROR] Sign script not found: %SCRIPT%
    if not defined NEWFOGL_SIGN_NOPAUSE pause
    exit /b 1
)

if /i "%~1"=="cert" goto :create_cert
if not "%~1"=="" goto :sign_path

powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%"
goto :check

:sign_path
powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" -ExePath "%~1"
goto :check

:create_cert
powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" -Mode cert

:check
if errorlevel 1 (
    echo.
    echo [ERROR] Signing failed, please check certificate and network
    if not defined NEWFOGL_SIGN_NOPAUSE pause
    exit /b 1
)

echo.
echo Signing complete
if not defined NEWFOGL_SIGN_NOPAUSE pause
