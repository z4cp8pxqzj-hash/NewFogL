@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title NewFogL 分批提交

cd /d "%~dp0"

if not exist ".git" (
    echo [错误] 当前目录不是仓库根: %CD%
    goto END
)

REM 每个批次 = 一组路径 + 一条提交信息（当前未提交的改动）
set "B1=newfog-loader/src/main/java/com/newfogl/loader/scanner/LoaderDetector.java newfog-loader/src/main/java/com/newfogl/loader/scanner/MetadataScanner.java newfog-loader/src/main/java/com/newfogl/loader/scanner/UniversalRoomChooser.java newfog-loader/src/main/java/com/newfogl/loader/scanner/UniversalJarSelfTest.java newfog-loader/src/main/java/com/newfogl/loader/preflight/DuplicateChecker.java"
set "M1=feat(loader): 通用 jar 只进一个房间"

set "B2=newfog-loader/src/main/java/com/newfogl/loader/scanner/ForbiddenCompatChecker.java newfog-loader/src/main/java/com/newfogl/loader/scanner/ForbiddenCompatSelfTest.java"
set "M2=feat(loader): 写死拦截信雅互联并放行 META-INF 打包"

set "B3=newfog-loader/src/main/java/com/newfogl/loader/version/LoaderVersion.java newfog-loader/src/main/java/com/newfogl/loader/Main.java"
set "M3=chore(loader): 加载器版本号单一来源（1.1.0）"

set "B4=commit-batches.bat"
set "M4=chore: 分批提交脚本改为手动菜单"

REM 直接运行 = 手动菜单；带参数时执行单次动作
if "%~1"=="" goto MENU
if /i "%~1"=="list" goto LIST
if /i "%~1"=="all" goto ALL
if /i "%~1"=="status" goto STATUS
if "%~1"=="1" goto ONE1
if "%~1"=="2" goto ONE2
if "%~1"=="3" goto ONE3
if "%~1"=="4" goto ONE4
goto USAGE

:MENU
echo.
echo ========================================
echo   NewFogL 分批提交（手动选择）
echo ========================================
call :MENU_LINE B1 1 "%M1%"
call :MENU_LINE B2 2 "%M2%"
call :MENU_LINE B3 3 "%M3%"
call :MENU_LINE B4 4 "%M4%"
echo.
echo   输入序号提交单批，例如 1
echo   输入多个序号按顺序提交，例如 1 3
echo   L 查看文件明细   S 工作区状态   A 全部提交   Q 退出
set "CHOICE="
set /p "CHOICE=请选择> "
if not defined CHOICE goto MENU
if /i "!CHOICE!"=="q" goto END
if /i "!CHOICE!"=="l" (
    call :LIST_PLAN
    goto MENU
)
if /i "!CHOICE!"=="s" (
    git status --short
    goto MENU
)
if /i "!CHOICE!"=="a" (
    call :ALL_BATCHES
    goto MENU
)
for %%N in (!CHOICE!) do (
    call :RUN_ONE %%N
)
echo.
echo [提示] 当前剩余改动：
git status --short
goto MENU

:ONE1
call :RUN_ONE 1
goto END

:ONE2
call :RUN_ONE 2
goto END

:ONE3
call :RUN_ONE 3
goto END

:ONE4
call :RUN_ONE 4
goto END

:ALL
call :ALL_BATCHES
echo.
echo [提示] 全部批次处理完毕，剩余未归类改动：
git status --short
goto END

:LIST
call :LIST_PLAN
echo [提示] 不带参数运行可进入手动菜单
goto END

:STATUS
echo 当前工作区状态：
echo.
git status --short
echo.
echo [提示] 未出现在上面 4 个批次里的文件不会被本脚本提交。
goto END

:USAGE
echo 用法:
echo   commit-batches.bat          手动菜单，逐批选择提交
echo   commit-batches.bat list     预览分批计划（只读）
echo   commit-batches.bat 1-4      只提交指定批次
echo   commit-batches.bat all      一次性依次提交全部批次
echo   commit-batches.bat status   查看工作区状态
echo.
echo 说明:
echo   - 每个批次只 git add 自己声明的路径，提交信息随批次固定
echo   - 暂存区非空时会中止，避免把别的改动带进当前批次
echo   - 不会 push；推送请自行执行 git push
goto END

:MENU_LINE
set "LINE_COUNT=0"
for /f %%c in ('git status --short -- !%~1! 2^>nul ^| find /c /v ""') do set "LINE_COUNT=%%c"
echo   [%~2] !LINE_COUNT! 个改动   %~3
exit /b 0

:LIST_PLAN
echo.
echo 分批计划（只预览，不提交）：
echo.
call :SHOW B1 "%M1%"
call :SHOW B2 "%M2%"
call :SHOW B3 "%M3%"
call :SHOW B4 "%M4%"
exit /b 0

:ALL_BATCHES
call :COMMIT_BATCH B1 "%M1%"
if errorlevel 1 exit /b 1
call :COMMIT_BATCH B2 "%M2%"
if errorlevel 1 exit /b 1
call :COMMIT_BATCH B3 "%M3%"
if errorlevel 1 exit /b 1
call :COMMIT_BATCH B4 "%M4%"
if errorlevel 1 exit /b 1
exit /b 0

:RUN_ONE
if "%1"=="1" call :COMMIT_BATCH B1 "%M1%"
if "%1"=="1" exit /b %errorlevel%
if "%1"=="2" call :COMMIT_BATCH B2 "%M2%"
if "%1"=="2" exit /b %errorlevel%
if "%1"=="3" call :COMMIT_BATCH B3 "%M3%"
if "%1"=="3" exit /b %errorlevel%
if "%1"=="4" call :COMMIT_BATCH B4 "%M4%"
if "%1"=="4" exit /b %errorlevel%
echo [提示] 忽略无效序号: %1
exit /b 1

:SHOW
echo [%1] %~2
git status --short -- !%1! 2>nul
echo.
exit /b 0

:COMMIT_BATCH
set "BATCH_VAR=%1"
set "BATCH_MSG=%~2"
call :CHECK_CLEAN
if errorlevel 1 exit /b 1
for %%P in (!%BATCH_VAR%!) do (
    call :ADDPATH "%%P"
    if errorlevel 1 exit /b 1
)
call :FINISH "%BATCH_MSG%"
exit /b %errorlevel%

:CHECK_CLEAN
git diff --cached --name-only >"%TEMP%\newfog-staged.txt" 2>nul
for /f %%c in ('type "%TEMP%\newfog-staged.txt" ^| find /c /v ""') do set "STAGED=%%c"
if not "!STAGED!"=="0" (
    echo [中止] 暂存区已有 !STAGED! 个改动，请先提交或取消暂存
    echo        查看: git diff --cached --name-only
    exit /b 1
)
exit /b 0

:ADDPATH
git add -- %1 >"%TEMP%\newfog-add.log" 2>&1
if not errorlevel 1 exit /b 0
findstr /c:"did not match" "%TEMP%\newfog-add.log" >nul 2>&1
if not errorlevel 1 (
    echo [提示] 跳过不存在的路径: %~1
    exit /b 0
)
echo [失败] git add %~1
type "%TEMP%\newfog-add.log"
exit /b 1

:FINISH
set "COMMIT_MSG=%~1"
git diff --cached --name-only >"%TEMP%\newfog-staged.txt" 2>nul
for /f %%c in ('type "%TEMP%\newfog-staged.txt" ^| find /c /v ""') do set "COUNT=%%c"
if "!COUNT!"=="0" (
    echo [跳过] 本批没有可提交的改动: !COMMIT_MSG!
    exit /b 0
)
git commit -m "!COMMIT_MSG!" >nul
if errorlevel 1 (
    echo [失败] 提交失败: !COMMIT_MSG!
    exit /b 1
)
echo [完成] !COMMIT_MSG!，共 !COUNT! 个文件
exit /b 0

:END
if "%~1"=="" pause
endlocal
