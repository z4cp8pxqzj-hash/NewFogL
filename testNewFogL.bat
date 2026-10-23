@echo off
chcp 936 >nul
title NewFogL 启动器测试

:MAIN
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL 编译 + 运行
echo ========================================
echo.

REM ============ 检查是否还有启动器窗口在运行 ============
REM 崩溃留下的僵尸进程没有窗口，直接忽略
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [警告] NewFogL 仍在运行，会占用要重新生成的 exe。
choice /c RQ /n /m "[R] 结束进程并重新编译    [Q] 退出 "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [信息] 正在结束 NewFogL，等待进程退出...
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

REM ============ 定位 exe ============
set "EXE=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [错误] 找不到文件: %EXE%
    goto ASK_INPUT
)

REM ============ 在当前控制台运行 ============
echo.
echo ========================================
echo   正在运行 NewFogL
echo ========================================
echo.

REM 用 /b 保持同一个控制台，chcp 936 让后续提示正常显示
start /b "" "%EXE%"

REM 给窗口一点出现时间，再做第一次检查
ping -n 3 127.0.0.1 >nul

echo [信息] NewFogL 已启动。
echo   按 R 重新编译并运行，按 Q 退出
echo   （启动器关闭后会自动提示退出）
echo.

REM ============ 每秒轮询一次 ============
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

REM choice 每次等待 1 秒，X 表示这段时间没有按键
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
