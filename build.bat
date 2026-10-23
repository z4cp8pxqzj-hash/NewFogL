@echo off
chcp 65001 >nul
title NewFogL 编译

echo ========================================
echo   NewFogL 编译
echo ========================================
echo.

REM 自动查找 JDK
set "JAVA_HOME="

REM 先检查环境变量
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\javac.exe" goto :found
)
REM 只搜 JDK 21，不搜其他版本
set "JAVA_HOME="

REM Eclipse Adoptium 的 JDK 21
for /d %%i in ("C:\Program Files\Eclipse Adoptium\jdk-21*") do (
    if exist "%%i\bin\javac.exe" (
        set "JAVA_HOME=%%i"
        goto :found
    )
)

REM Oracle / OpenJDK 官方安装路径
for /d %%i in ("C:\Program Files\Java\jdk-21*") do (
    if exist "%%i\bin\javac.exe" (
        set "JAVA_HOME=%%i"
        goto :found
    )
)

REM Microsoft JDK 21
for /d %%i in ("C:\Program Files\Microsoft\jdk-21*") do (
    if exist "%%i\bin\javac.exe" (
        set "JAVA_HOME=%%i"
        goto :found
    )
)

REM Zulu JDK 21
for /d %%i in ("C:\Program Files\Zulu\zulu-21*") do (
    if exist "%%i\bin\javac.exe" (
        set "JAVA_HOME=%%i"
        goto :found
    )
)

REM Amazon Corretto 21
for /d %%i in ("C:\Program Files\Amazon Corretto\jdk21*") do (
    if exist "%%i\bin\javac.exe" (
        set "JAVA_HOME=%%i"
        goto :found
    )
)

echo [错误] 找不到 JDK 21
echo.
echo 请检查：
echo 1. 是否安装了 JDK 21（不是 JDK 17）
echo 2. 安装路径是否在以下目录之一：
echo    - C:\Program Files\Eclipse Adoptium\jdk-21*
echo    - C:\Program Files\Java\jdk-21*
echo    - C:\Program Files\Microsoft\jdk-21*
echo    - C:\Program Files\Zulu\zulu-21*
echo    - C:\Program Files\Amazon Corretto\jdk21*
echo.
echo 下载地址: https://adoptium.net/temurin/releases/?version=21
echo.
pause
exit /b 1

:found
echo [信息] 使用 JDK: %JAVA_HOME%
echo.

REM 编译目标
set "SRC_DIR=newfog-loader\src\main\java"
set "OUT_DIR=newfog-loader\build\classes"

if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

echo [信息] 编译目录: %SRC_DIR%
echo [信息] 输出目录: %OUT_DIR%
echo [信息] 正在编译 Java 源文件...
for /f %%c in ('dir /s /b "%SRC_DIR%\*.java" ^| find /c /v ""') do echo [信息] 源文件数量: %%c
for /f "delims=" %%f in ('dir /s /b "%SRC_DIR%\*.java"') do echo   编译 %%~nxf
echo.

REM 查找所有 .java 文件并编译
dir /s /b "%SRC_DIR%\*.java" > "%TEMP%\newfogl-sources.txt" 2>nul

if not exist "%TEMP%\newfogl-sources.txt" (
    echo [错误] 找不到任何 .java 文件
    pause
    exit /b 1
)

"%JAVA_HOME%\bin\javac.exe" -encoding UTF-8 -d "%OUT_DIR%" @"%TEMP%\newfogl-sources.txt"

if errorlevel 1 (
    echo.
    echo [失败] 编译出错
    pause
    exit /b 1
)

echo.
echo ========================================
echo   编译成功
echo ========================================
echo.
echo 输出目录: %OUT_DIR%
echo.

if not "%~1"=="nopause" pause