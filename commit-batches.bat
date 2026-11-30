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
set "B1=newfog-loader/src/main/java/com/newfogl/loader/mixin newfog-loader/lib newfog-loader/src/main/resources build.bat"
set "M1=feat(loader): Mixin 引擎落地、错误拒绝与依赖分发"

set "B2=newfog-loader/src/main/java/com/newfogl/loader/approval"
set "M2=feat(loader): 转换审批、Mixin 扫描与访问转换"

set "B3=newfog-loader/src/main/java/com/newfogl/loader/jij newfog-loader/src/main/java/com/newfogl/loader/bootstrap/mapping"
set "M3=feat(loader): jar-in-jar 可见性与命名空间映射"

set "B4=newfog-loader/src/main/java/com/newfogl/loader/sandbox newfog-loader/src/main/java/com/newfogl/loader/launcher newfog-loader/src/main/java/com/newfogl/loader/model newfog-loader/src/main/java/com/newfogl/loader/util newfog-loader/src/main/java/com/newfogl/loader/bootstrap/GameBootstrap.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/ModDiscovery.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/HostAgent.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/EntrypointSelfTest.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/LoadOrderRecorder.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/ModAnnotationScanner.java newfog-loader/src/main/java/com/newfogl/loader/bootstrap/NestedModDiscoverySelfTest.java"
set "M4=feat(loader): 沙盒启动、预转换阶段与宿主挂载"

set "B5=newfogl-launcher/src newfogl-launcher/resources newfogl-launcher/certs newfogl-launcher/CMakeLists.txt"
set "M5=feat(launcher): 安装器就位、模组浏览与界面调整"

set "B6=docs THIRD-PARTY-NOTICES.md .gitignore buildNewFogL.bat sign.bat tools"
set "M6=docs: 同步三加载器、Mixin 与构建约定"

set "B7=commit-batches.bat"
set "M7=chore: 新增分批提交脚本"

if "%~1"=="" goto ALL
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

:ONE1
call :COMMIT_BATCH B1 "%M1%"
goto END

:ONE2
call :COMMIT_BATCH B2 "%M2%"
goto END

:ONE3
call :COMMIT_BATCH B3 "%M3%"
goto END

:ONE4
call :COMMIT_BATCH B4 "%M4%"
goto END

:ONE5
call :COMMIT_BATCH B5 "%M5%"
goto END

:ONE6
call :COMMIT_BATCH B6 "%M6%"
goto END

:ONE7
call :COMMIT_BATCH B7 "%M7%"
goto END

:ALL
call :COMMIT_BATCH B1 "%M1%"
if errorlevel 1 goto END
call :COMMIT_BATCH B2 "%M2%"
if errorlevel 1 goto END
call :COMMIT_BATCH B3 "%M3%"
if errorlevel 1 goto END
call :COMMIT_BATCH B4 "%M4%"
if errorlevel 1 goto END
call :COMMIT_BATCH B5 "%M5%"
if errorlevel 1 goto END
call :COMMIT_BATCH B6 "%M6%"
if errorlevel 1 goto END
call :COMMIT_BATCH B7 "%M7%"
if errorlevel 1 goto END
echo.
echo [提示] 全部批次处理完毕，剩余未归类改动：
git status --short
goto END

:LIST
echo 分批计划（只预览，不提交）：
echo.
call :SHOW B1 "%M1%"
call :SHOW B2 "%M2%"
call :SHOW B3 "%M3%"
call :SHOW B4 "%M4%"
call :SHOW B5 "%M5%"
call :SHOW B6 "%M6%"
call :SHOW B7 "%M7%"
echo [提示] 执行某批: commit-batches.bat 序号    全部: commit-batches.bat all
goto END

:STATUS
echo 当前工作区状态：
echo.
git status --short
echo.
echo [提示] 未出现在上面 6 个批次里的文件不会被本脚本提交。
goto END

:USAGE
echo 用法:
echo   commit-batches.bat          直接运行 = 依次提交全部批次
echo   commit-batches.bat list     预览分批计划（只读）
echo   commit-batches.bat 1-7      只提交指定批次
echo   commit-batches.bat all      同直接运行
echo   commit-batches.bat status   查看工作区状态
echo.
echo 说明:
echo   - 每个批次只 git add 自己声明的路径，提交信息随批次固定
echo   - 暂存区非空时会中止，避免把别的改动带进当前批次
echo   - 不会 push；推送请自行执行 git push
goto END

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
