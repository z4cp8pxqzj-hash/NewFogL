@echo off
chcp 65001 >nul
title NewFogL 测试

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

REM ============ 检查 Main.java ============
set "MAIN_SRC=%~dp0newfog-loader\src\main\java\com\newfogl\loader\Main.java"

if not exist "%MAIN_SRC%" (
    echo.
    echo [信息] Main.java 不存在，跳过运行
    pause
    exit /b 0
)

REM ============ 运行 ============
echo.
echo ========================================
echo   运行 Main
echo ========================================
echo.

cd /d "%~dp0newfog-loader\build\classes"
"%JAVA_HOME%\bin\java" -Dfile.encoding=UTF-8 com.newfogl.loader.Main

echo.
pause