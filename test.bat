@echo off
chcp 936 >nul
title NewFogL ??????????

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
echo   NewFogL ?????? ???? + ????
echo ========================================
echo.

REM ============ ???? build.bat ???? ============
call "build.bat" nopause
if errorlevel 1 (
    echo.
    echo [????] ??????????
    goto ASK_INPUT
)

REM ============ ???? JAVA_HOME ============
if not defined JAVA_HOME (
    echo [????] ?????? JAVA_HOME??
    goto ASK_INPUT
)
if not exist "%JAVA_HOME%\bin\java.exe" (
    echo [????] JAVA_HOME ???????? java.exe: %JAVA_HOME%\bin\java.exe
    goto ASK_INPUT
)

if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [????] ?????? Main.class??
    goto ASK_INPUT
)
if not exist "%MODS_DIR%" (
    echo [????] ?????? test-mods ??????
    goto ASK_INPUT
)

REM ============ ???????????? ============
if not exist "%VERSION_DIR%" mkdir "%VERSION_DIR%"
if not exist "%CACHE_DIR%" mkdir "%CACHE_DIR%"
if not exist "newfog-loader\build\logs" mkdir "newfog-loader\build\logs"

REM ============ ???? ============
echo.
echo ========================================
echo   ??????????
echo ========================================
echo.
echo JDK:     %JAVA_HOME%
echo mods:    %MODS_DIR%
echo ????????: %VERSION_DIR%
echo.

REM ???????????? UTF-8???????????????? [STATE] ????????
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
echo   ??????????????????: %RC%
echo ========================================

:ASK_INPUT
echo.
choice /c RQ /n /m "[R] ??????????????    [Q] ???? "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK_INPUT
