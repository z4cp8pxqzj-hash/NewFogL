@echo off
chcp 936 >nul
title NewFogL 加载器测试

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
echo   NewFogL 加载器 编译 + 运行
echo ========================================
echo.

REM ============ 调用 build.bat 编译 ============
call "build.bat" nopause
if errorlevel 1 (
    echo.
    echo [失败] 编译失败。
    goto ASK_INPUT
)

REM ============ 查找 JDK 21 ============
set "JAVA_HOME21="
for /d %%i in ("C:\Program Files\Java\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME21=%%i"
)
for /d %%i in ("C:\Program Files\Eclipse Adoptium\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME21=%%i"
)
for /d %%i in ("C:\Program Files\Microsoft\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME21=%%i"
)
if not defined JAVA_HOME21 (
    echo [错误] 找不到 JDK 21。
    goto ASK_INPUT
)

if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [错误] 找不到 Main.class。
    goto ASK_INPUT
)
if not exist "%MODS_DIR%" (
    echo [错误] 找不到 test-mods 目录。
    goto ASK_INPUT
)

REM ============ 准备测试路径 ============
if not exist "%VERSION_DIR%" mkdir "%VERSION_DIR%"
if not exist "%CACHE_DIR%" mkdir "%CACHE_DIR%"
if not exist "newfog-loader\build\logs" mkdir "newfog-loader\build\logs"

REM ============ 运行 ============
echo.
echo ========================================
echo   正在运行加载器
echo ========================================
echo.
echo JDK:     %JAVA_HOME21%
echo mods:    %MODS_DIR%
echo 实例目录: %VERSION_DIR%
echo.

REM 加载器输出是 UTF-8：运行期间把控制台切到 65001，直接实时显示；
REM 结束后立刻切回 936，后面的中文提示仍然正常
chcp 65001 >nul
"%JAVA_HOME21%\bin\java" -Dfile.encoding=UTF-8 -cp "%CLASSES%" com.newfogl.loader.Main ^
 --instance test ^
 --mods-dir "%MODS_DIR%" ^
 --cache-dir "%CACHE_DIR%" ^
 --versions-dir "%VERSION_DIR%" ^
 --config "%CONFIG_FILE%" ^
 --log-file "%LOG_FILE%"
set "RC=%ERRORLEVEL%"
chcp 936 >nul

echo.
echo ========================================
echo   运行结束，退出码: %RC%
echo ========================================

:ASK_INPUT
echo.
choice /c RQ /n /m "[R] 重新编译并运行    [Q] 退出 "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK_INPUT
