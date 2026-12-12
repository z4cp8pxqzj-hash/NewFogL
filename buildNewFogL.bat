@echo off
setlocal enabledelayedexpansion
chcp 437 >nul
title NewFogL Build

echo ========================================
echo   NewFogL Build
echo ========================================
echo.

REM ============ Project path ============
set "PROJECT_DIR=%~dp0newfogl-launcher\"

if not exist "!PROJECT_DIR!CMakeLists.txt" (
    echo [ERROR] CMakeLists.txt not found
    echo.
    echo Current path: !PROJECT_DIR!CMakeLists.txt
    echo Please check newfogl-launcher\CMakeLists.txt
    echo.
    pause
    exit /b 1
)

echo [INFO] Project dir: !PROJECT_DIR!
echo.

REM ============ Find cmake ============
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
    echo [ERROR] cmake not found
    pause
    exit /b 1
)
if not exist "%CMAKE_EXE%" (
    echo [ERROR] Invalid cmake path: %CMAKE_EXE%
    pause
    exit /b 1
)

echo [INFO] cmake: %CMAKE_EXE%

if "%VS_MAJOR%"=="18" set "VS_GENERATOR=Visual Studio 18 2026"
if "%VS_MAJOR%"=="17" set "VS_GENERATOR=Visual Studio 17 2022"
if "%VS_MAJOR%"=="16" set "VS_GENERATOR=Visual Studio 16 2019"
if "%VS_MAJOR%"=="15" set "VS_GENERATOR=Visual Studio 15 2017"

cd /d "!PROJECT_DIR!"

REM ============ Clean old build ============
if exist "build" (
    echo [INFO] Cleaning old build dir: build
    rmdir /s /q build
)
if exist "build" (
    echo [ERROR] Failed to delete build dir
    pause
    exit /b 1
)

REM ============ Configure ============
echo.
echo [Step 1] Configure CMake
if defined VS_GENERATOR (
    echo [INFO] generator: !VS_GENERATOR!
    "%CMAKE_EXE%" -B build -G "!VS_GENERATOR!" -A x64
) else (
    "%CMAKE_EXE%" -B build
)
if errorlevel 1 (
    echo.
    echo [ERROR] CMake configuration failed
    pause
    exit /b 1
)

REM ============ Build ============
echo.
echo [Step 2] Build
"%CMAKE_EXE%" --build build --config Release
if errorlevel 1 (
    echo.
    echo [ERROR] Build failed
    pause
    exit /b 1
)

REM ============ Sign & publish ============
REM Sign failure does not block publishing, only warns
REM Unsigned exe still works normally
echo.
echo [Step 3] Sign and publish
set "NEWFOGL_SIGN_NOPAUSE=1"
call "%~dp0sign.bat" "!PROJECT_DIR!build\Release\NewFogL.exe"
if errorlevel 1 (
    echo [WARN] Signing exe failed, skipped
    echo        Please check sign.bat certificate configuration
) else (
    echo [INFO] Signing done
)

echo.
echo ========================================
echo   Build complete
echo ========================================
echo.
echo Output: !PROJECT_DIR!build\Release\NewFogL.exe
echo.

if not "%~1"=="nopause" pause
