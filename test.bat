@echo off
chcp 65001 >nul
title NewFogL 测试

echo ========================================
echo   NewFogL 编译 + 运行
echo ========================================
echo.

REM ============ 调用 build.bat 编译 ============
call "%~dp0build.bat" nopause

if errorlevel 1 (
    echo.
    echo [失败] 编译失败，无法运行
    pause
    exit /b 1
)

REM ============ 找 JDK 21 ============
set "JAVA_HOME="

for /d %%i in ("C:\Program Files\Java\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME=%%i"
)
for /d %%i in ("C:\Program Files\Eclipse Adoptium\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME=%%i"
)
for /d %%i in ("C:\Program Files\Microsoft\jdk-21*") do (
    if exist "%%i\bin\java.exe" set "JAVA_HOME=%%i"
)

if not defined JAVA_HOME (
    echo [错误] 找不到 JDK 21
    pause
    exit /b 1
)

REM ============ 检查编译产物 ============
set "CLASSES=%~dp0newfog-loader\build\classes"

if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [错误] 找不到 Main.class
    echo 请先运行 build.bat
    pause
    exit /b 1
)

REM ============ mod 目录 ============
set "MODS_DIR=%~dp0test-mods"

if not exist "%MODS_DIR%" (
    echo [错误] 找不到 test-mods 目录
    echo 请确认 %MODS_DIR%
    pause
    exit /b 1
)

REM ============ 运行 ============
echo.
echo ========================================
echo   运行 Main
echo ========================================
echo.
echo JDK:      %JAVA_HOME%
echo mods 目录: %MODS_DIR%
echo.

cd /d "%~dp0"
"%JAVA_HOME%\bin\java" -Dfile.encoding=UTF-8 -cp "newfog-loader\build\classes" com.newfogl.loader.Main "%MODS_DIR%"

echo.
echo ========================================
echo   运行结束
echo ========================================
echo.
pause