@echo off
chcp 437 >nul
title NewFogL Test

cd /d "%~dp0"

set "MODS_DIR=test-mods"
set "CLASSES=newfog-loader\build\classes"
set "CACHE_DIR=newfog-loader\build\cache"
set "VERSION_DIR=test-mc\versions\test"
set "CONFIG_FILE=%VERSION_DIR%\instance.json"
set "LOG_FILE=newfog-loader\build\logs\runtime.log"

:START
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL Test (build + run)
echo ========================================
echo.

REM ============ Run build.bat to compile ============
call "build.bat" nopause
if errorlevel 1 (
    echo.
    echo [ERROR] Build failed
    goto ASK_INPUT
)

REM ============ Check JAVA_HOME ============
if not defined JAVA_HOME (
    echo [ERROR] JAVA_HOME is not set
    goto ASK_INPUT
)
if not exist "%JAVA_HOME%\bin\java.exe" (
    echo [ERROR] java.exe not found under JAVA_HOME: %JAVA_HOME%\bin\java.exe
    goto ASK_INPUT
)

if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [ERROR] Main.class not found
    goto ASK_INPUT
)
if not exist "%MODS_DIR%" (
    echo [ERROR] test-mods directory not found
    goto ASK_INPUT
)

REM ============ Prepare directories ============
if not exist "%VERSION_DIR%" mkdir "%VERSION_DIR%"
if not exist "%CACHE_DIR%" mkdir "%CACHE_DIR%"
if not exist "newfog-loader\build\logs" mkdir "newfog-loader\build\logs"

REM ============ Run ============
echo.
echo ========================================
echo   Running loader
echo ========================================
echo.
echo JDK:     %JAVA_HOME%
echo mods:    %MODS_DIR%
echo version: %VERSION_DIR%
echo.

REM Launch loader; read UTF-8 output, show [STATE] lines
"%JAVA_HOME%\bin\java" -Dfile.encoding=UTF-8 -cp "%CLASSES%" com.newfogl.loader.Main ^
 --instance test ^
 --mods-dir "%MODS_DIR%" ^
 --cache-dir "%CACHE_DIR%" ^
 --versions-dir "%VERSION_DIR%" ^
 --config "%CONFIG_FILE%" ^
 --log-file "%LOG_FILE%"
set "RC=%ERRORLEVEL%"

echo.
echo ========================================
echo   Loader exit code: %RC%
echo ========================================

:ASK_INPUT
echo.
choice /c RQ /n /m "[R] Rebuild & run again    [Q] Quit "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK_INPUT
