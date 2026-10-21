@echo off
chcp 65001 >nul
title NewFogL Launcher Test

:MAIN
cls
echo ========================================
echo   NewFogL Build + Run
echo ========================================
echo.

REM ============ Check for a running launcher window ============
REM Zombie processes left by crashes have no window, so ignore them
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [WARN] NewFogL is still running and will lock the output exe.
set "killChoice="
set /p "killChoice=Type run to kill it and rebuild, or out to exit: "

if /i "%killChoice%"=="out" exit /b 0
if /i "%killChoice%"=="run" (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [INFO] Killing NewFogL, waiting for it to exit...
    ping -n 3 127.0.0.1 >nul
    goto CHECK_RUNNING
)

echo [WARN] Invalid input, try again.
echo.
goto CHECK_RUNNING

:BUILD
REM ============ Build ============
call "%~dp0buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [FAIL] Build failed, cannot run.
    goto ASK_INPUT
)

REM ============ Locate exe ============
set "EXE=%~dp0newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [ERROR] Not found: %EXE%
    goto ASK_INPUT
)

REM ============ Run in the same console ============
echo.
echo ========================================
echo   Running NewFogL
echo ========================================
echo.

cd /d "%~dp0newfogl-launcher"

REM /b keeps the same console so chcp 65001 applies to the app output
start /b "" "%EXE%"

REM Give the window time to appear before the first check
ping -n 3 127.0.0.1 >nul

echo [INFO] NewFogL started.
echo   [R] Rebuild and run    [O] Quit
echo   (Exit notice appears automatically when the launcher closes)
echo.

REM ============ Poll once per second ============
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

REM choice times out after 1 second; X means no key pressed
choice /c ROX /n /t 1 /d X >nul
if errorlevel 3 goto WAIT_RUNNING
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto WAIT_RUNNING

:ASK_INPUT
set "choice="
set /p "choice=Type run to rebuild and run, or out to exit: "

if /i "%choice%"=="run" (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
if /i "%choice%"=="out" exit /b 0

echo.
echo [WARN] Invalid input, try again.
echo.
goto ASK_INPUT