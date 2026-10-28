@echo off
chcp 936 >nul
title NewFogL ����������

echo ========================================
echo   NewFogL ����������
echo ========================================
echo.

REM ֻ�� JAVA_HOME�������κΰ�װĿ¼
if not defined JAVA_HOME (
    echo [����] δ���� JAVA_HOME��
    echo ��� JAVA_HOME ָ�� JDK 21 ��װĿ¼�����ԡ�
    pause
    exit /b 1
)
if not exist "%JAVA_HOME%\bin\javac.exe" (
    echo [����] JAVA_HOME ���Ҳ��� javac.exe
    echo ��ǰ JAVA_HOME: %JAVA_HOME%
    pause
    exit /b 1
)

echo [��Ϣ] ʹ�� JDK: %JAVA_HOME%
echo.

REM ���Ŀ¼
set "SRC_DIR=newfog-loader\src\main\java"
set "OUT_DIR=newfog-loader\build\classes"

if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

echo [��Ϣ] ����Ŀ¼: %SRC_DIR%
echo [��Ϣ] ���Ŀ¼: %OUT_DIR%
echo [��Ϣ] ���ڱ��� Java Դ�ļ�...
for /f %%c in ('dir /s /b "%SRC_DIR%\*.java" ^| find /c /v ""') do echo [��Ϣ] Դ�ļ�����: %%c
for /f "delims=" %%f in ('dir /s /b "%SRC_DIR%\*.java"') do echo   ���� %%~nxf
echo.

REM �ռ����� .java �ļ����б�
dir /s /b "%SRC_DIR%\*.java" > "%TEMP%\newfogl-sources.txt" 2>nul

if not exist "%TEMP%\newfogl-sources.txt" (
    echo [����] �Ҳ����κ� .java �ļ�
    pause
    exit /b 1
)

REM ������ jar ��ͬʱ������Ϸ���̣�JRE 17���� classpath��
REM ���Ա����� --release 17 ���룬���� GameBootstrap �� JRE 17 �»ᱨ UnsupportedClassVersionError
"%JAVA_HOME%\bin\javac.exe" --release 17 -encoding UTF-8 -d "%OUT_DIR%" @"%TEMP%\newfogl-sources.txt"

if errorlevel 1 (
    echo.
    echo [ʧ��] �������
    pause
    exit /b 1
)

echo.
echo ========================================
echo   ����ɹ�
echo ========================================
echo.
echo ���Ŀ¼: %OUT_DIR%
echo.

if not "%~1"=="nopause" pause
