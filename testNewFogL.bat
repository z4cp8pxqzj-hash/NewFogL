@echo off
chcp 65001 >nul
title NewFogL 启动器测试

echo ========================================
echo   NewFogL 启动器编译 + 运行
echo ========================================
echo.

REM ============ 调 build ============
call "%~dp0buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [失败] 编译失败，无法运行
    pause
    exit /b 1
)

REM ============ 找 exe ============
set "EXE=%~dp0newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [错误] 找不到 %EXE%
    pause
    exit /b 1
)

REM ============ 运行 ============
echo.
echo ========================================
echo   运行 NewFogL
echo ========================================
echo.

cd /d "%~dp0newfogl-launcher"
"%EXE%"

echo.
echo ========================================
echo   运行结束
echo ========================================
echo.
pause