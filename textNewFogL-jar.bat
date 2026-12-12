@echo off
chcp 437 >nul
title NewFogL Build + Package Loader

cd /d "%~dp0"

set "CLASSES=newfog-loader\build\classes"
set "JAR_EMBED_DIR=newfogl-launcher\resources\loader"
set "JAR_OUT_DIR=newfogl-launcher\build\Release\NewFogL\core"
set "JAR_NAME=newfog-loader.jar"
set "MAIN_CLASS=com.newfogl.loader.Main"

:START
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL Build + Package Loader
echo ========================================
echo.

REM ============ Compile source ============
echo.
echo [Step 1/3] Compile source
echo.
call "%~dp0build.bat" nopause
if errorlevel 1 (
    echo.
    echo [ERROR] Compilation failed, cannot continue
    goto ASK
)

REM ============ Package jar ============
if not defined JAVA_HOME (
    echo [ERROR] JAVA_HOME is not set
    goto ASK
)
if not exist "%JAVA_HOME%\bin\jar.exe" (
    echo [ERROR] jar.exe not found under JAVA_HOME: %JAVA_HOME%\bin\jar.exe
    goto ASK
)
if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [ERROR] Main.class not found, please compile source first
    goto ASK
)

echo.
echo [Step 2/3] Package jar
echo.
if not exist "%JAR_EMBED_DIR%" mkdir "%JAR_EMBED_DIR%"
if not exist "%JAR_OUT_DIR%" mkdir "%JAR_OUT_DIR%"
if exist "%CLASSES%\%JAR_NAME%" del /f /q "%CLASSES%\%JAR_NAME%"
if exist "%JAR_EMBED_DIR%\%JAR_NAME%" del /f /q "%JAR_EMBED_DIR%\%JAR_NAME%"
if exist "%JAR_OUT_DIR%\%JAR_NAME%" del /f /q "%JAR_OUT_DIR%\%JAR_NAME%"

echo JDK:    %JAVA_HOME%
echo Input: %CLASSES%
echo Embed: %JAR_EMBED_DIR%\%JAR_NAME%
echo Output: %JAR_OUT_DIR%\%JAR_NAME%
echo.

"%JAVA_HOME%\bin\jar.exe" --create --file "%JAR_EMBED_DIR%\%JAR_NAME%" --main-class %MAIN_CLASS% -C "%CLASSES%" .
if errorlevel 1 (
    echo.
    echo [ERROR] Packaging failed
    goto ASK
)

REM ============ Build executable ============
echo.
echo [Step 3/3] Use CMake to pack jar into exe
echo.
call "%~dp0buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [ERROR] Build failed
    goto ASK
)

REM Copy the packaged jar to the Release output dir
copy /y "%JAR_EMBED_DIR%\%JAR_NAME%" "%JAR_OUT_DIR%\%JAR_NAME%" >nul

REM ============ Complete ============
for %%A in ("%JAR_OUT_DIR%\%JAR_NAME%") do set "JAR_SIZE=%%~zA"
echo.
echo ========================================
echo   Build complete
echo ========================================
echo.
echo jar size: %JAR_SIZE% bytes
echo exe path: newfogl-launcher\build\Release\NewFogL.exe
echo main class: %MAIN_CLASS%
echo.
echo Embed: %JAR_EMBED_DIR%\%JAR_NAME% packed into exe by CMake
echo       Released to ^<exe dir^>\NewFogL\core\newfog-loader.jar on first launch

:ASK
echo.
choice /c RQ /n /m "[R] Rebuild again    [Q] Quit "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK
