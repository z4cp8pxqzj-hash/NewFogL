@echo off
chcp 437 >nul
title NewFogL Test + Run

:MAIN
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL Test + Run
echo ========================================
echo.

REM ============ Check if NewFogL is already running ============
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [WARN] NewFogL is already running. Please close it first.
choice /c RQ /n /m "[R] Kill and restart NewFogL    [Q] Quit "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [INFO] NewFogL killed. Restarting...
    ping -n 3 127.0.0.1 >nul
    goto CHECK_RUNNING
)
goto CHECK_RUNNING

:BUILD
cd /d "%~dp0"
REM ============ Build ============
call "buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [ERROR] Build failed
    goto ASK_INPUT
)

REM ============ Check exe ============
set "EXE=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [ERROR] Executable not found: %EXE%
    goto ASK_INPUT
)

REM ============ Launch NewFogL ============
echo.
echo ========================================
echo   Launching NewFogL
echo ========================================
echo.

start /b "" "%EXE%"

REM Wait for startup
ping -n 3 127.0.0.1 >nul

echo [INFO] NewFogL launched
echo   Press R to force-restart it, Q to quit
echo   The window will auto-close once NewFogL exits
echo.

REM ============ Monitor until exit ============
:WAIT_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"

if "%RUNCOUNT%"=="0" (
    echo.
    echo ========================================
    echo   NewFogL.exe has exited
    echo ========================================
    echo.
    goto ASK_INPUT
)

REM choice waits 1s; default X keeps polling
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
choice /c RQ /n /m "[R] Build and run again    [Q] Quit "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto ASK_INPUT
