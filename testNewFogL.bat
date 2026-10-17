@echo off
chcp 65001 >nul
title NewFogL 启动器测试

:MAIN
cls
echo ========================================
echo   NewFogL 启动器编译 + 运行
echo ========================================
echo.

REM ============ 调 build ============
call "%~dp0buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [失败] 编译失败，无法运行
    goto ASK_INPUT
)

REM ============ 找 exe ============
set "EXE=%~dp0newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [错误] 找不到 %EXE%
    goto ASK_INPUT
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

:ASK_INPUT
set "choice="
set /p "choice=输入 run 重新编译并运行，输入 out 退出: "

if /i "%choice%"=="run" goto MAIN
if /i "%choice%"=="out" exit /b 0

echo.
echo [提示] 无效的输入，请重新输入。
echo.
goto ASK_INPUT