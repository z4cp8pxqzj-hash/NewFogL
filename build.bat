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
set "LIB_DIR=newfog-loader\lib"
set "RES_DIR=newfog-loader\src\main\resources"

REM 全量编译：每次都清空整个 build 目录（classes + 运行缓存），
REM 避免旧 class、旧缓存与上次解包的依赖干扰本次结果
set "BUILD_DIR=newfog-loader\build"
if exist "%BUILD_DIR%" (
    echo [信息] 全量清理编译缓存: %BUILD_DIR%
    rmdir /s /q "%BUILD_DIR%"
)
if exist "%BUILD_DIR%" (
    echo [错误] 无法清空编译缓存，可能仍被占用: %BUILD_DIR%
    pause
    exit /b 1
)
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"
del /f /q "%TEMP%\newfogl-sources.txt" 2>nul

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
"%JAVA_HOME%\bin\javac.exe" --release 17 -encoding UTF-8 -proc:none -cp "%LIB_DIR%\*" -d "%OUT_DIR%" @"%TEMP%\newfogl-sources.txt"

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

REM 编译期依赖（sponge-mixin、ASM）解包进输出目录：
REM 加载器 jar 同时是游戏进程的 classpath，游戏进程没有 lib 目录，
REM 不解包的话 Mixin 引擎在真实启动时会 NoClassDefFoundError
if exist "%LIB_DIR%" (
    echo [信息] 解包编译期依赖...
    pushd "%OUT_DIR%"
    for %%J in ("%~dp0%LIB_DIR%\*.jar") do "%JAVA_HOME%\bin\jar.exe" xf "%%~fJ"
    popd
)

if exist "%RES_DIR%" (
    echo [信息] 复制资源到输出目录...
    xcopy "%RES_DIR%\*" "%OUT_DIR%\" /E /I /Y >nul
)

if not "%~1"=="nopause" pause
