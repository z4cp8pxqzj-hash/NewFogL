@echo off
cd /d "%~dp0"
chcp 437 >nul
title NewFogL Build
echo ========================================
echo   NewFogL Build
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
set "SRC_DIR=newfog-loader\src\main\java"
set "OUT_DIR=newfog-loader\build\classes"
set "LIB_DIR=newfog-loader\lib"
set "COMPILE_LIB_DIR=newfog-loader\lib-compile"
set "RES_DIR=newfog-loader\src\main\resources"
REM Compile-time-only dependencies (official fabric-loader): not packed into
REM newfog-loader.jar. At runtime the fabric room provides them on its own
REM classpath; adapter classes are loaded by a separate child loader.
set "COMPILE_CP=%LIB_DIR%\*"
if exist "%COMPILE_LIB_DIR%\*.jar" set "COMPILE_CP=%COMPILE_CP%;%COMPILE_LIB_DIR%\*"
REM Clean classes and build outputs before rebuilding
set "BUILD_DIR=newfog-loader\build"
if exist "%BUILD_DIR%" (
    echo [INFO] Cleaning build dir: %BUILD_DIR%
    rmdir /s /q "%BUILD_DIR%"
)
if exist "%BUILD_DIR%" (
    echo [ERROR] Failed to delete build dir, check usage: %BUILD_DIR%
    pause
    exit /b 1
)
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"
del /f /q "%TEMP%\newfogl-sources.txt" 2>nul
echo [INFO] Source dir: %SRC_DIR%
echo [INFO] Output dir: %OUT_DIR%
echo [INFO] Counting Java source files...
for /f %%c in ('dir /s /b "%SRC_DIR%\*.java" ^| find /c /v ""') do echo [INFO] Source count: %%c
for /f "delims=" %%f in ('dir /s /b "%SRC_DIR%\*.java"') do echo   compile %%~nxf
echo.
REM Generate the .java source manifest
dir /s /b "%SRC_DIR%\*.java" > "%TEMP%\newfogl-sources.txt" 2>nul
if not exist "%TEMP%\newfogl-sources.txt" (
    echo [ERROR] No .java source files found
    pause
    exit /b 1
)
REM Bytecode version for the jar is compiled against JRE 17
REM Use --release 17 so GameBootstrap does not throw UnsupportedClassVersionError under JRE 17
"%JAVA_HOME%\bin\javac.exe" --release 17 -encoding UTF-8 -proc:none -cp "%COMPILE_CP%" -d "%OUT_DIR%" @"%TEMP%\newfogl-sources.txt"
if errorlevel 1 (
    echo.
    echo [ERROR] Compilation failed
    pause
    exit /b 1
)
echo.
echo ========================================
echo   Build successful
echo ========================================
echo.
echo Output dir: %OUT_DIR%
echo.
REM Unpack dependency libs sponge-mixin and ASM etc.
REM Unpack jar deps into the classpath dir to avoid
REM Mixin-related NoClassDefFoundError at runtime
if exist "%LIB_DIR%" (
    echo [INFO] Unpacking dependency libs...
    pushd "%OUT_DIR%"
    for %%J in ("%~dp0%LIB_DIR%\*.jar") do "%JAVA_HOME%\bin\jar.exe" xf "%%~fJ"
    popd
)
if exist "%RES_DIR%" (
    echo [INFO] Copying resource files...
    xcopy "%RES_DIR%\*" "%OUT_DIR%\" /E /I /Y >nul
)
REM Build the NewFog Forge adapter jar (M08-007 deploy locator).
REM It ships beside the loader build output and must never be packed
REM into newfog-loader.jar: the locator class lives only in the BOOT
REM module layer of the Forge room.
call newfog-forge-adapter\build-adapter.bat nopause
if errorlevel 1 (
    echo.
    echo [ERROR] Forge adapter build failed
    pause
    exit /b 1
)
if not "%~1"=="nopause" pause
