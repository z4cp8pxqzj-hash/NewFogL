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

REM ============ ����Ƿ������������������� ============
REM �������µĽ�ʬ����û�д��ڣ�ֱ�Ӻ���
:CHECK_RUNNING
set "RUNCOUNT=0"
for /f "usebackq delims=" %%A in (`powershell -NoProfile -Command "try { (Get-Process -Name NewFogL -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Measure-Object).Count } catch { 0 }"`) do set "RUNCOUNT=%%A"
if "%RUNCOUNT%"=="0" goto BUILD

echo [����] NewFogL �������У���ռ��Ҫ�������ɵ� exe��
choice /c RQ /n /m "[R] �������̲����±���    [Q] �˳� "
if errorlevel 2 exit /b 0
if errorlevel 1 (
    taskkill /f /im NewFogL.exe >nul 2>nul
    echo [��Ϣ] ���ڽ��� NewFogL���ȴ������˳�...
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

REM ============ ��λ exe ============
set "EXE=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE%" (
    echo [����] �Ҳ����ļ�: %EXE%
    goto ASK_INPUT
)

REM ============ �ڵ�ǰ����̨���� ============
echo.
echo ========================================
echo   �������� NewFogL
echo ========================================
echo.

start /b "" "%EXE%"

REM ������һ�����ʱ�䣬������һ�μ��
ping -n 3 127.0.0.1 >nul

echo [��Ϣ] NewFogL ��������
echo   �� R ���±��벢���У��� Q �˳�
echo   ���������رպ���Զ���ʾ�˳���
echo.

REM ============ ÿ����ѯһ�� ============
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

REM choice ÿ�εȴ� 1 �룬X ��ʾ���ʱ��û�а���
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
