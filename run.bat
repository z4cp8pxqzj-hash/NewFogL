@echo off
chcp 65001 >nul
title NewFogL - 测试菜单

:: 切换到这个 bat 所在的目录（项目根目录）
cd /d "%~dp0"

:: 检查 exe 是否存在
set "EXE_PATH=newfogl-launcher\build\Release\NewFogL.exe"
if not exist "%EXE_PATH%" (
    echo [错误] 找不到 NewFogL.exe，请先运行 newfogl-launcher\testNewFogL.bat 编译。
    pause
    exit /b 1
)

:menu
cls
echo ========================================
echo  NewFogL 测试菜单
echo ========================================
echo.
echo  [1] 运行所有模块自检 (--selftest)
echo  [2] 测试启动流程 (__smoke_test__)
echo  [0] 退出
echo.
set /p choice=请选择:

if "%choice%"=="1" goto selftest
if "%choice%"=="2" goto launchtest
if "%choice%"=="0" exit /b 0
goto menu

:selftest
cls
echo ========================================
echo  运行所有模块自检
echo ========================================
echo.
"%EXE_PATH%" --selftest
echo.
pause
goto menu

:launchtest
cls
echo ========================================
echo  测试真实启动流程 (实例: __smoke_test__)
echo  注意：由于缺少 jre-21 和 newfog-loader.jar
echo  预期会在这里报错，这是正常的。
echo ========================================
echo.
"%EXE_PATH%" __smoke_test__
echo.
echo 退出码: %errorlevel%
echo.
pause
goto menu