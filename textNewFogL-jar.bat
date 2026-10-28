@echo off
chcp 936 >nul
title NewFogL ������ + ������ ������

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
echo   NewFogL ������ + ������ ������
echo ========================================
echo.

REM ============ ��һ������������� ============
echo.
echo [���� 1/3] ���������
echo.
call "build.bat" nopause
if errorlevel 1 (
    echo.
    echo [ʧ��] ����������ʧ�ܣ���ֹ�������̡�
    goto ASK
)

REM ============ �ڶ�������������� jar ============
if not defined JAVA_HOME (
    echo [����] δ���� JAVA_HOME��
    goto ASK
)
if not exist "%JAVA_HOME%\bin\jar.exe" (
    echo [����] JAVA_HOME ���Ҳ��� jar.exe: %JAVA_HOME%\bin\jar.exe
    goto ASK
)
if not exist "%CLASSES%\com\newfogl\loader\Main.class" (
    echo [����] �Ҳ��� Main.class������������û�б���ɹ���
    goto ASK
)

echo.
echo [���� 2/3] ��������� jar
echo.
if not exist "%JAR_EMBED_DIR%" mkdir "%JAR_EMBED_DIR%"
if not exist "%JAR_OUT_DIR%" mkdir "%JAR_OUT_DIR%"
if exist "%CLASSES%\%JAR_NAME%" del /f /q "%CLASSES%\%JAR_NAME%"
if exist "%JAR_EMBED_DIR%\%JAR_NAME%" del /f /q "%JAR_EMBED_DIR%\%JAR_NAME%"
if exist "%JAR_OUT_DIR%\%JAR_NAME%" del /f /q "%JAR_OUT_DIR%\%JAR_NAME%"

echo JDK:    %JAVA_HOME%
echo ԴĿ¼: %CLASSES%
echo Ƕ��Դ: %JAR_EMBED_DIR%\%JAR_NAME%
echo ���:   %JAR_OUT_DIR%\%JAR_NAME%
echo.

"%JAVA_HOME%\bin\jar.exe" --create --file "%JAR_EMBED_DIR%\%JAR_NAME%" --main-class %MAIN_CLASS% -C "%CLASSES%" .
if errorlevel 1 (
    echo.
    echo [ʧ��] ���ʧ�ܡ�
    goto ASK
)

REM ============ ������������������ ============
echo.
echo [���� 3/3] ������������CMake ��Ѽ����� jar Ƕ�� exe��
echo.
call "buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [ʧ��] ����������ʧ�ܡ�
    goto ASK
)

REM ������������ɺ� Release Ŀ¼�Ѵ��ڣ��ٷ�һ�� jar ����ֱ�Ӻ˶�
copy /y "%JAR_EMBED_DIR%\%JAR_NAME%" "%JAR_OUT_DIR%\%JAR_NAME%" >nul

REM ============ ��� ============
for %%A in ("%JAR_OUT_DIR%\%JAR_NAME%") do set "JAR_SIZE=%%~zA"
set /a JAR_MB=%JAR_SIZE% / 1048576

echo.
echo ========================================
echo   ȫ���ɹ�
echo ========================================
echo.
echo ������ jar: %JAR_OUT_DIR%\%JAR_NAME%
echo jar ��С:   %JAR_SIZE% �ֽڣ�Լ %JAR_MB% MB��
echo ������ exe: newfogl-launcher\build\Release\NewFogL.exe
echo ����:       %MAIN_CLASS%
echo.
echo ˵��: %JAR_EMBED_DIR%\%JAR_NAME% �ѱ� CMake Ƕ�� exe��
echo       �״��������Զ��ͷŵ� ^<exeĿ¼^>\NewFogL\core\newfog-loader.jar��

:ASK
echo.
choice /c RQ /n /m "[R] ���±��벢���    [Q] �˳� "
if errorlevel 2 exit /b 0
if errorlevel 1 goto START
goto ASK
