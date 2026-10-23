@echo off
chcp 65001 >nul
title NewFogL 加载器打包

cd /d "%~dp0"

set "CLASSES=newfog-loader\build\classes"
REM 先产出到 resources\loader，供 CMake 嵌进 exe
set "JAR_EMBED_DIR=newfogl-launcher\resources\loader"
REM 再复制一份到启动器 Release 目录，开发期直接运行也能用
set "JAR_OUT_DIR=newfogl-launcher\build\Release\NewFogL\core"
set "JAR_NAME=newfog-loader.jar"
set "MAIN_CLASS=com.newfogl.loader.Main"

:START
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL 加载器 编译 + 打包
echo ========================================
echo.

REM ============ 先编译 ============
call "build.bat" nopause
if errorlevel 1 (
    echo.
    echo [失败] 编译失败，无法打包。
    goto ASK
)

REM ============ 只看 JAVA_HOME ============
if not defined JAVA_HOME (
    echo [错误] 未设置 JAVA_HOME。
    goto ASK
)
if not exist "%JAVA_HOME%\bin\jar.exe" (
    echo [错误] JAVA_HOME 下找不到 jar.exe: %JAVA_HOME%\bin\jar.exe
    goto ASK
)

if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [错误] 找不到 Main.class，编译可能没有产出。
    goto ASK
)

REM ============ 打包 ============
if not exist "%JAR_EMBED_DIR%" mkdir "%JAR_EMBED_DIR%"
if not exist "%JAR_OUT_DIR%" mkdir "%JAR_OUT_DIR%"
REM 清掉以前误落在 classes 里的旧 jar，避免把它自己打进新 jar
if exist "%CLASSES%\%JAR_NAME%" del /f /q "%CLASSES%\%JAR_NAME%"
if exist "%JAR_EMBED_DIR%\%JAR_NAME%" del /f /q "%JAR_EMBED_DIR%\%JAR_NAME%"
if exist "%JAR_OUT_DIR%\%JAR_NAME%" del /f /q "%JAR_OUT_DIR%\%JAR_NAME%"

echo.
echo ========================================
echo   正在打包
echo ========================================
echo.
echo JDK:   %JAVA_HOME%
echo 源目录: %CLASSES%
echo 嵌入源: %JAR_EMBED_DIR%\%JAR_NAME%
echo 输出:   %JAR_OUT_DIR%\%JAR_NAME%
echo.

"%JAVA_HOME%\bin\jar.exe" --create --file "%JAR_EMBED_DIR%\%JAR_NAME%" --main-class %MAIN_CLASS% -C "%CLASSES%" .
if errorlevel 1 (
    echo.
    echo [失败] 打包失败。
    goto ASK
)

REM 复制到 Release，开发期直接运行 exe 时读取这一份
copy /y "%JAR_EMBED_DIR%\%JAR_NAME%" "%JAR_OUT_DIR%\%JAR_NAME%" >nul
if errorlevel 1 (
    echo.
    echo [失败] 复制到 Release 目录失败。
    goto ASK
)

REM ============ 校验产物 ============
for %%A in ("%JAR_OUT_DIR%\%JAR_NAME%") do set "JAR_SIZE=%%~zA"
set /a JAR_MB=%JAR_SIZE% / 1048576

echo.
echo ========================================
echo   打包成功
echo ========================================
echo.
echo 文件: %JAR_OUT_DIR%\%JAR_NAME%
echo 大小: %JAR_SIZE% 字节（约 %JAR_MB% MB）
echo 入口: %MAIN_CLASS%
echo.
echo 提示: %JAR_EMBED_DIR%\%JAR_NAME% 会被 CMake 嵌入 exe，
echo       首次启动自动释放到 ^<exe目录^>\NewFogL\core\newfog-loader.jar。
echo       Release 目录下的这一份供开发期直接运行使用。

:ASK
echo.
choice /c RQ /n /m "[R] 重新编译并打包    [Q] 退出 "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK
