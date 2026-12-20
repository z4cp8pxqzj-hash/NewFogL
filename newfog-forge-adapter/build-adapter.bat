@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"
chcp 437 >nul
title NewFog Forge Adapter Build
echo ========================================
echo   NewFog Forge Adapter Build (M08-007)
echo   Deploy-dir locator for the Forge room
echo ========================================
echo.
if not defined JAVA_HOME (
    echo [ERROR] JAVA_HOME is not set
    echo Please set JAVA_HOME to a JDK 21 installation directory
    pause
    exit /b 1
)
if not exist "%JAVA_HOME%\bin\javac.exe" (
    echo [ERROR] javac.exe not found under JAVA_HOME
    echo JAVA_HOME: %JAVA_HOME%
    pause
    exit /b 1
)
echo [INFO] JDK: %JAVA_HOME%
echo.
REM Single source of truth for the version: ForgeRoomLoader compares the
REM adapter jar manifest Implementation-Version against LoaderVersion.VERSION
REM and aborts (L4) on mismatch, so the manifest version is generated here
REM instead of being hand-maintained in manifest.mf.
set "VERSION_SRC=..\newfog-loader\src\main\java\com\newfogl\loader\version\LoaderVersion.java"
if not exist "%VERSION_SRC%" (
    echo [ERROR] LoaderVersion.java not found: %VERSION_SRC%
    pause
    exit /b 1
)
set "LOADER_VERSION="
for /f "usebackq delims=" %%L in (`findstr /r /c:"String VERSION =" "%VERSION_SRC%"`) do set "LOADER_VERSION=%%L"
if not defined LOADER_VERSION (
    echo [ERROR] LoaderVersion.VERSION line not found in %VERSION_SRC%
    pause
    exit /b 1
)
for /f "tokens=7 delims=; " %%V in ("!LOADER_VERSION!") do set "LOADER_VERSION=%%~V"
if "!LOADER_VERSION!"=="" (
    echo [ERROR] LoaderVersion.VERSION could not be parsed out of %VERSION_SRC%
    pause
    exit /b 1
)
echo [INFO] Loader version: !LOADER_VERSION!
echo.
set "MF_TMP=build\manifest.generated.mf"
set "SRC_DIR=src"
set "OUT_DIR=build\classes"
set "COMPILE_CP=..\newfog-loader\lib-compile\*"
REM Deliver to the launcher resource dir: this is the only layout the launcher
REM can embed (CMakeLists.txt resources/loader) and RuntimeDeployer can mirror.
REM newfog-loader\build is git-ignored, so a jar there never reaches the shipped exe.
set "OUT_DIR_RES=..\newfogl-launcher\resources\loader"
set "OUT_JAR=%OUT_DIR_RES%\newfog-forge-adapter.jar"
REM Bytecode version target JRE 17, same as build.bat
if exist "build" rmdir /s /q "build"
mkdir "%OUT_DIR%"
echo [INFO] Compiling adapter sources...
"%JAVA_HOME%\bin\javac.exe" --release 17 -encoding UTF-8 -proc:none -cp "%COMPILE_CP%" -d "%OUT_DIR%" "%SRC_DIR%\newfogl\forge\adapter\NewFogDeployLocator.java"
if errorlevel 1 (
    echo.
    echo [ERROR] Adapter compilation failed
    pause
    exit /b 1
)
echo [INFO] Copying META-INF resources...
xcopy "%SRC_DIR%\META-INF\*" "%OUT_DIR%\META-INF\" /E /I /Y >nul
if not exist "%OUT_DIR_RES%" mkdir "%OUT_DIR_RES%"
REM manifest.mf keeps no version; the version line is injected here so the
REM jar always matches the loader it was compiled against.
REM Redirect-first form is deliberate: "text>" would eat the handle and
REM "text > file" leaves a trailing space in the manifest line.
>"%MF_TMP%" echo Manifest-Version: 1.0
>>"%MF_TMP%" echo Implementation-Title: newfog-forge-adapter
>>"%MF_TMP%" echo Implementation-Version: !LOADER_VERSION!
>>"%MF_TMP%" echo Automatic-Module-Name: newfogl.forge.adapter
echo [INFO] Packaging adapter jar...
"%JAVA_HOME%\bin\jar.exe" cfm "%OUT_JAR%" "%MF_TMP%" -C "%OUT_DIR%" .
if errorlevel 1 (
    echo.
    echo [ERROR] Adapter jar packaging failed
    pause
    exit /b 1
)
REM ForgeRoomLoader looks for the adapter beside the loader code source.
REM Dev runs use -cp newfog-loader\build\classes, so keep a sibling copy there;
REM the shipped exe uses the copy released to NewFogL\core.
set "OUT_DEV=..\newfog-loader\build\newfog-forge-adapter.jar"
if not exist "..\newfog-loader\build" mkdir "..\newfog-loader\build"
copy /y "%OUT_JAR%" "%OUT_DEV%" >nul
if errorlevel 1 (
    echo.
    echo [ERROR] Adapter jar dev copy failed: %OUT_DEV%
    pause
    exit /b 1
)
echo.
echo ========================================
echo   Adapter build successful
echo ========================================
echo.
echo Output jar: %OUT_JAR%
echo.
echo NOTE: run build.bat first if the loader classes are missing;
echo build.bat rebuilds the loader and then calls this script, so the
echo adapter jar stays in sync with the loader it is compiled against.
echo.
if not "%~1"=="nopause" pause
