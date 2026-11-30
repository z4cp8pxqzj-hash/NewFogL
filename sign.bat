@echo off
chcp 936 >nul
title NewFogL 代码签名
setlocal

set "SCRIPT=%~dp0tools\sign.ps1"

if not exist "%SCRIPT%" (
    echo [错误] 找不到 %SCRIPT%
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
    echo [失败] 签名流程未通过
    if not defined NEWFOGL_SIGN_NOPAUSE pause
    exit /b 1
)

echo.
if not defined NEWFOGL_SIGN_NOPAUSE pause
