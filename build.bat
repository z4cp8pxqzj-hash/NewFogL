@echo off
chcp 936 >nul
title NewFogL 加载器编译

echo ========================================
echo   NewFogL 加载器编译
echo ========================================
echo.

REM 只认 JAVA_HOME，不猜任何安装目录
if not defined JAVA_HOME (
    echo [错误] 未设置 JAVA_HOME。
    echo 请把 JAVA_HOME 指向 JDK 21 安装目录后重试。
    pause
    exit /b 1
)
if not exist "%JAVA_HOME%\bin\javac.exe" (
    echo [错误] JAVA_HOME 下找不到 javac.exe
    echo 当前 JAVA_HOME: %JAVA_HOME%
    pause
    exit /b 1
)

echo [信息] 使用 JDK: %JAVA_HOME%
echo.

REM 输出目录
set "SRC_DIR=newfog-loader\src\main\java"
set "OUT_DIR=newfog-loader\build\classes"

REM 全量编译：先清空输出目录，避免已删除源文件留下旧 class
if exist "%OUT_DIR%" (
    echo [信息] 清理旧输出目录: %OUT_DIR%
    rmdir /s /q "%OUT_DIR%"
)
if exist "%OUT_DIR%" (
    echo [错误] 无法清空输出目录，可能仍被占用: %OUT_DIR%
    pause
    exit /b 1
)
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

echo [信息] 编译目录: %SRC_DIR%
echo [信息] 输出目录: %OUT_DIR%
echo [信息] 正在全量编译 Java 源文件...
for /f %%c in ('dir /s /b "%SRC_DIR%\*.java" ^| find /c /v ""') do echo [信息] 源文件数量: %%c
for /f "delims=" %%f in ('dir /s /b "%SRC_DIR%\*.java"') do echo   编译 %%~nxf
echo.

REM 收集所有 .java 文件到列表
dir /s /b "%SRC_DIR%\*.java" > "%TEMP%\newfogl-sources.txt" 2>nul

if not exist "%TEMP%\newfogl-sources.txt" (
    echo [错误] 找不到任何 .java 文件
    pause
    exit /b 1
)

REM 加载器 jar 会同时进入游戏进程（JRE 17）的 classpath，
REM 所以必须用 --release 17 编译，否则 GameBootstrap 在 JRE 17 下会报 UnsupportedClassVersionError
"%JAVA_HOME%\bin\javac.exe" --release 17 -encoding UTF-8 -d "%OUT_DIR%" @"%TEMP%\newfogl-sources.txt"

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
