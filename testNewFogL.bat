@echo off
chcp 936 >nul
title NewFogL ����������

:MAIN
cd /d "%~dp0"
cls
echo ========================================
echo   NewFogL ���� + ����
echo ========================================
echo.

REM ============ ����������Ƿ��Ѿ������� ============
REM ����ǰ�����ȹر��������е� exe���������ӻ�ʧ��
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [��ʾ] NewFogL �������У�����ǰ��Ҫ�ȹرա�
choice /c RQ /n /m "[R] �������̲����±���    [Q] �˳� "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [��Ϣ] �ѽ��� NewFogL���ȴ��˳�...
    ping -n 3 127.0.0.1 >nul
    goto CHECK_RUNNING
)
goto CHECK_RUNNING

:BUILD
cd /d "%~dp0"
REM ============ ���� ============
call "buildNewFogL.bat" nopause
if errorlevel 1 (
    echo.
    echo [ʧ��] ����ʧ�ܡ�
    goto ASK_INPUT
)

REM ============ ��� exe ============
set "EXE=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [����] �Ҳ�����ִ���ļ�: %EXE%
    goto ASK_INPUT
)

REM ============ ��������� ============
echo.
echo ========================================
echo   ���� NewFogL
echo ========================================
echo.

start /b "" "%EXE%"

REM �ȴ����̴�������
ping -n 3 127.0.0.1 >nul

echo [��Ϣ] NewFogL ������
echo   �� R �������̲����±��룬�� Q �˳�
echo   �ر���Ϸ���ں󱾴��ڻ�������
echo.

REM ============ �ȴ����н��� ============
:WAIT_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"

if "%RUNCOUNT%"=="0" (
    echo.
    echo ========================================
    echo   NewFogL.exe ���˳�
    echo ========================================
    echo.
    goto ASK_INPUT
)

REM choice ��ʱ 1 �룬��ʱ���� X �����������Ƿ񻹻���
choice /c RQX /n /t 1 /d X >nul
if errorlevel 3 goto WAIT_RUNNING
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto WAIT_RUNNING

:ASK_INPUT
echo.
choice /c RQ /n /m "[R] ���±��벢����    [Q] �˳� "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    goto MAIN
)
goto ASK_INPUT
