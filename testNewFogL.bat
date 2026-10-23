@echo off
chcp 65001 >nul
title NewFogL 启动器测试

:MAIN
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL 编译 + 运行
echo ========================================
echo.

REM ============ 检查启动器是否已经在运行 ============
REM 编译前必须先关闭正在运行的 exe，否则链接会失败
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [提示] NewFogL 正在运行，编译前需要先关闭。
choice /c RQ /n /m "[R] 结束进程并重新编译    [Q] 退出 "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [信息] 已结束 NewFogL，等待退出...
    ping -n 3 127.0.0.1 >nul
    goto CHECK_RUNNING
)
goto CHECK_RUNNING

:BUILD
cd /d "%~dp0"
REM ============ 编译 ============
call "buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [失败] 编译失败。
    goto ASK_INPUT
)

REM ============ 检查 exe ============
set "EXE=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [错误] 找不到可执行文件: %EXE%
    goto ASK_INPUT
)

REM ============ 启动并监控 ============
echo.
echo ========================================
echo   启动 NewFogL
echo ========================================
echo.

start /b "" "%EXE%"

REM 等待进程创建窗口
ping -n 3 127.0.0.1 >nul

echo [信息] NewFogL 已启动
echo   按 R 结束进程并重新编译，按 Q 退出
echo   关闭游戏窗口后本窗口会继续监控
echo.

REM ============ 等待运行结束 ============
:WAIT_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"

if "%RUNCOUNT%"=="0" (
    echo.
    echo ========================================
    echo   NewFogL.exe 已退出
    echo ========================================
    echo.
    goto ASK_INPUT
)

REM choice 超时 1 秒，超时按下 X 继续检查进程是否还活着
choice /c RQX /n /t 1 /d X >nul
if errorlevel 3 goto WAIT_RUNNING
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto WAIT_RUNNING

:ASK_INPUT
echo.
choice /c RQ /n /m "[R] 重新编译并运行    [Q] 退出 "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto ASK_INPUT
