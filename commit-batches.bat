@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title NewFogL 分批提交

cd /d "%~dp0"

if not exist ".git" (
    echo [错误] 当前目录不是仓库根: %CD%
    goto END
)

REM 每个批次 = 一组路径 + 一条提交信息
REM 提交顺序按依赖关系排列，前面的批次不依赖后面的改动

set "B1=newfogl-launcher/src/app/LaunchFlow.cpp newfogl-launcher/src/process/ProcessLauncher.cpp newfogl-launcher/src/process/ProcessLauncher.h newfogl-launcher/src/net/WinHttpProxy.h newfogl-launcher/src/net/FileDownloader.cpp newfogl-launcher/src/net/HttpClient.cpp newfogl-launcher/src/ui/InstanceSettingsPage.cpp newfogl-launcher/src/ui/SettingsPage.cpp newfog-loader/src/main/java/com/newfogl/loader/launcher/LaunchArguments.java newfog-loader/src/main/java/com/newfogl/loader/launcher/JvmArgsBuilder.java newfog-loader/src/main/java/com/newfogl/loader/launcher/GameProcessLauncher.java newfog-loader/src/main/java/com/newfogl/loader/launcher/ExternalLauncher.java newfog-loader/src/main/java/com/newfogl/loader/launcher/ExternalLauncherSelfTest.java"
set "M1=fix(launcher): 正版会话、系统代理与内存安全分配"

set "B2=newfog-loader/src/main/java/com/newfogl/loader/approval/NamespaceMapper.java newfog-loader/src/main/java/com/newfogl/loader/approval/PreTransformer.java newfog-loader/src/main/java/com/newfogl/loader/approval/PreTransformSelfTest.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/GameBootstrap.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/mapping/IntermediaryToOfficialMappings.java newfog-loader/src/main/java/com/newfogl/loader/launcher/LaunchStage.java newfog-loader/src/main/java/com/newfogl/loader/launcher/PreTransformStage.java newfog-loader/src/main/java/com/newfogl/loader/launcher/ScriptGenerator.java newfog-loader/src/main/java/com/newfogl/loader/mixin/MixinEngine.java newfog-loader/src/main/java/com/newfogl/loader/model/LoaderProfile.java newfog-loader/src/main/java/com/newfogl/loader/model/RoomRequirements.java newfog-loader/src/main/java/com/newfogl/loader/sandbox/RuntimeApprovalGate.java"
set "M2=feat(loader): SRG 预转换、审批与单房间 Mixin 收口"

set "B3=newfog-loader/src/main/java/com/newfogl/loader/scanner/LoaderDetector.java newfog-loader/src/main/java/com/newfogl/loader/scanner/MetadataScanner.java newfog-loader/src/main/java/com/newfogl/loader/scanner/UniversalRoomChooser.java newfogl-launcher/src/resource/ModJarReader.cpp newfogl-launcher/src/resource/ModJarReader.h newfogl-launcher/src/ui/ModManagePage.cpp newfogl-launcher/src/ui/ModManagePage.h"
set "M3=feat(scanner): 通用 jar 按证据与包倾向归属，Mod 管理按加载器分组"

set "B4=newfog-loader/src/main/java/com/newfogl/loader/model/RoomRequirementsSelfTest.java newfog-loader/src/main/java/com/newfogl/loader/sandbox/FabricRealModProbe.java newfog-loader/src/main/java/com/newfogl/loader/sandbox/FabricSimplePathSelfTest.java newfog-loader/src/main/java/net/fabricmc/loader/api/entrypoint"
set "M4=test(loader): 房间要求、Fabric 简单链路与真实模组探针"

set "B5=build.bat buildNewFogL.bat tools/sign.ps1"
set "M5=chore(build): 每次全量清理编译缓存，签名改本地"

set "B6=newfog-loader/src/main/java/com/newfogl/loader/version/LoaderVersion.java newfogl-launcher/CMakeLists.txt newfogl-launcher/resources/loader/newfog-loader.jar docs/02开发接口文档（启动器与mod加载器）.txt docs/03mod加载器开发文档（NewFog）.txt docs/04启动器开发文档（NewFogL）.txt docs/11三加载器共存与转换审批设计（NewFog）.txt"
set "M6=chore(release): 升到 1.3.0，同步文档与加载器资源"

set "B7=commit-batches.bat"
set "M7=chore: 分批提交脚本按当前改动重排"

REM 直接传参 = 手动挑选要执行的批次
if "%~1"=="" goto MENU
if /i "%~1"=="list" goto LIST
if /i "%~1"=="all" goto ALL
if /i "%~1"=="status" goto STATUS
if "%~1"=="1" goto ONE1
if "%~1"=="2" goto ONE2
if "%~1"=="3" goto ONE3
if "%~1"=="4" goto ONE4
if "%~1"=="5" goto ONE5
if "%~1"=="6" goto ONE6
if "%~1"=="7" goto ONE7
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
call :MENU_LINE B5 5 "%M5%"
call :MENU_LINE B6 6 "%M6%"
call :MENU_LINE B7 7 "%M7%"
echo.
echo   输入编号提交单个批次，例如：1
echo   输入多个编号提交多个批次，例如：1 3 5
echo   L 查看批次明细   S 查看仓库状态   A 全部提交   Q 退出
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

:ONE5
call :RUN_ONE 5
goto END

:ONE6
call :RUN_ONE 6
goto END

:ONE7
call :RUN_ONE 7
goto END

:ALL
call :ALL_BATCHES
echo.
echo [提示] 全部批次已执行，以下改动没有进入任何批次：
git status --short
goto END

:LIST
call :LIST_PLAN
echo [提示] 其余未列入批次的改动需要手动处理
goto END

:STATUS
echo 当前仓库状态：
echo.
git status --short
echo.
echo [提示] 未进入批次的改动不会被提交
goto END

:USAGE
echo 用法:
echo   commit-batches.bat          手动选择要提交的批次
echo   commit-batches.bat list     预览每个批次的路径与提交信息
echo   commit-batches.bat 1-7      只提交指定批次
echo   commit-batches.bat all      一次性提交全部批次
echo   commit-batches.bat status   查看仓库状态
echo.
echo 说明:
echo   - 每个批次只 git add 自己列出的路径，提交信息固定
echo   - 暂存区非空时会中止，避免把别的改动带进本次提交
echo   - 本脚本不 push，需要时请手动执行 git push
goto END

:MENU_LINE
set "LINE_COUNT=0"
for /f %%c in ('git status --short -- !%~1! 2^>nul ^| find /c /v ""') do set "LINE_COUNT=%%c"
echo   [%~2] !LINE_COUNT! 个文件   %~3
exit /b 0

:LIST_PLAN
echo.
echo 批次路径与提交信息预览：
echo.
call :SHOW B1 "%M1%"
call :SHOW B2 "%M2%"
call :SHOW B3 "%M3%"
call :SHOW B4 "%M4%"
call :SHOW B5 "%M5%"
call :SHOW B6 "%M6%"
call :SHOW B7 "%M7%"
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
call :COMMIT_BATCH B5 "%M5%"
if errorlevel 1 exit /b 1
call :COMMIT_BATCH B6 "%M6%"
if errorlevel 1 exit /b 1
call :COMMIT_BATCH B7 "%M7%"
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
if "%1"=="5" call :COMMIT_BATCH B5 "%M5%"
if "%1"=="5" exit /b %errorlevel%
if "%1"=="6" call :COMMIT_BATCH B6 "%M6%"
if "%1"=="6" exit /b %errorlevel%
if "%1"=="7" call :COMMIT_BATCH B7 "%M7%"
if "%1"=="7" exit /b %errorlevel%
echo [提示] 无效的批次编号: %1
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
    echo [中止] 暂存区已有 !STAGED! 个文件，请先提交或清空暂存区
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
    echo [跳过] 该批次没有可提交的改动: !COMMIT_MSG!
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
