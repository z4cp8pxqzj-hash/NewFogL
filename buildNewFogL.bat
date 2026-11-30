@echo off
setlocal enabledelayedexpansion
chcp 936 >nul
title NewFogL 启动器编译

echo ========================================
echo   NewFogL 启动器编译
echo ========================================
echo.

REM ============ 定位启动器项目目录 ============
set "PROJECT_DIR=%~dp0newfogl-launcher\"

if not exist "!PROJECT_DIR!CMakeLists.txt" (
    echo [错误] 找不到 CMakeLists.txt
    echo.
    echo 期望路径: !PROJECT_DIR!CMakeLists.txt
    echo 请确认 newfogl-launcher\CMakeLists.txt 存在
    echo.
    pause
    exit /b 1
)

echo [信息] 项目目录: !PROJECT_DIR!
echo.

REM ============ 找 cmake ============
set "CMAKE_EXE="
set "VS_GENERATOR="
set "VS_MAJOR="

for /f "delims=" %%i in ('where cmake 2^>nul') do (
    set "CMAKE_EXE=%%i"
    goto :cmake_found
)

set "VSWHERE="
if exist "%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" (
    set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
) else if exist "%ProgramFiles%\Microsoft Visual Studio\Installer\vswhere.exe" (
    set "VSWHERE=%ProgramFiles%\Microsoft Visual Studio\Installer\vswhere.exe"
)

if defined VSWHERE (
    for /f "usebackq tokens=*" %%i in (`"!VSWHERE!" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath 2^>nul`) do (
        set "VS_INSTALL=%%i"
    )
    for /f "usebackq tokens=1 delims=." %%i in (`"!VSWHERE!" -latest -property installationVersion 2^>nul`) do (
        set "VS_MAJOR=%%i"
    )
    if defined VS_INSTALL (
        set "CMAKE_EXE=!VS_INSTALL!\Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe"
    )
)

:cmake_found
if not defined CMAKE_EXE (
    echo [错误] 找不到 cmake
    pause
    exit /b 1
)
if not exist "%CMAKE_EXE%" (
    echo [错误] cmake 路径无效: %CMAKE_EXE%
    pause
    exit /b 1
)

echo [信息] cmake: %CMAKE_EXE%

if "%VS_MAJOR%"=="18" set "VS_GENERATOR=Visual Studio 18 2026"
if "%VS_MAJOR%"=="17" set "VS_GENERATOR=Visual Studio 17 2022"
if "%VS_MAJOR%"=="16" set "VS_GENERATOR=Visual Studio 16 2019"
if "%VS_MAJOR%"=="15" set "VS_GENERATOR=Visual Studio 15 2017"

cd /d "!PROJECT_DIR!"

REM ============ 清理旧 build ============
if exist "build\CMakeCache.txt" (
    if defined VS_GENERATOR (
        findstr /c:"%VS_GENERATOR%" "build\CMakeCache.txt" >nul 2>nul
        if errorlevel 1 (
            echo [信息] 检测到旧 generator，清空 build 目录
            rmdir /s /q build
        )
    )
)

REM ============ 配置 ============
echo.
echo [步骤1] 配置 CMake 工程
if defined VS_GENERATOR (
    echo [信息] generator: !VS_GENERATOR!
    "%CMAKE_EXE%" -B build -G "!VS_GENERATOR!" -A x64
) else (
    "%CMAKE_EXE%" -B build
)
if errorlevel 1 (
    echo.
    echo [失败] CMake 配置失败
    pause
    exit /b 1
)

REM ============ 编译 ============
echo.
echo [步骤2] 编译
"%CMAKE_EXE%" --build build --config Release
if errorlevel 1 (
    echo.
    echo [失败] 编译失败
    pause
    exit /b 1
)

REM ============ 代码签名 ============
REM 证书缺失或签名失败只提示，不让整个构建失败：
REM 干净克隆的机器上本来就没有证书，照样要能编出可用的 exe
echo.
echo [步骤3] 代码签名
set "NEWFOGL_SIGN_NOPAUSE=1"
call "%~dp0sign.bat" "!PROJECT_DIR!build\Release\NewFogL.exe"
if errorlevel 1 (
    echo [警告] 签名未完成，exe 保持未签名状态
    echo         先执行 sign.bat cert 生成证书，或放入正式证书后重试
) else (
    echo [完成] 已签名并通过校验
)

echo.
echo ========================================
echo   编译成功
echo ========================================
echo.
echo 输出: !PROJECT_DIR!build\Release\NewFogL.exe
echo.

if not "%~1"=="nopause" pause
