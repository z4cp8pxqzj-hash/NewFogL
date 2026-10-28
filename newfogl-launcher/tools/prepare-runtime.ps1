﻿<#
.SYNOPSIS
    生成启动器内置的 jre-17.zip 与 jre-21.zip。

.DESCRIPTION
    用 jlink 生成精简 JRE，再打包成 zip，交给 CMake 的 qt_add_resources 嵌入 exe。

    模块清单必须与 src/core/RuntimeDeployer.cpp 的 kRequiredModules 完全一致：
    少一个模块，启动期校验就会判定"缺少必需模块"，然后每次启动都重新释放，
    更糟的是游戏跑到一半才抛 NoClassDefFoundError。

.PARAMETER Jdk17
    用来生成 jre-17 的 JDK 根目录。不填则自动搜索。

.PARAMETER Jdk21
    用来生成 jre-21 的 JDK 根目录。不填则自动搜索。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\prepare-runtime.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\prepare-runtime.ps1 -Jdk17 "D:\jdk-17" -Jdk21 "D:\jdk-21"
#>
param(
    [string]$Jdk17 = "",
    [string]$Jdk21 = ""
)

$ErrorActionPreference = "Stop"

# ---------------------------------------------------------------------------
# 模块清单：把 JDK 里所有运行时模块都打进镜像，只排除开发工具
#   · 只要游戏、模组或三大加载器安装器可能用到，就留在镜像里
#   · 排除的都是编译、打包、诊断类工具，运行游戏用不到
#   · RuntimeDeployer.cpp 的 kRequiredModules 只校验其中 24 个关键模块，
#     不再与本清单逐项比对，避免以后加模块还要两边同步
# ---------------------------------------------------------------------------
$kExcludedModules = @(
    "jdk.jlink",       # jlink 自身
    "jdk.jmod",        # jmod 打包工具
    "jdk.jartool",     # jar 工具
    "jdk.jdeps",       # 依赖分析
    "jdk.javadoc",     # 文档生成
    "jdk.jshell",      # JShell
    "jdk.jpackage",    # 安装包生成
    "jdk.jcmd",        # 进程诊断命令
    "jdk.jconsole",    # JMX 控制台
    "jdk.jstatd"       # 性能统计守护进程
)

# ---------------------------------------------------------------------------
# 从指定 JDK 取出要打进镜像的模块
# ---------------------------------------------------------------------------
function Get-RuntimeModules {
    param([string]$JavaHome)

    $java = Join-Path $JavaHome "bin\java.exe"
    if (-not (Test-Path $java)) {
        throw "找不到 java.exe：$java"
    }

    $listed = & $java --list-modules
    if ($LASTEXITCODE -ne 0) {
        throw "无法列出模块：$java"
    }

    return @($listed |
             ForEach-Object { ($_ -split "@")[0].Trim() } |
             Where-Object { $_ -and $kExcludedModules -notcontains $_ } |
             Where-Object { $_ -notlike "jdk.incubator.*" })
}

# 关键模块（与 RuntimeDeployer.cpp 的 kRequiredModules 一致），
# 镜像里必定包含，这里只在日志里提示用途，不参与 jlink 参数
#   java.compiler   Mixin 0.8.7 注册注入点要用 javax.annotation.processing
#   java.desktop    三大加载器（Forge / NeoForge / Fabric）安装器要用 AWT
#   jdk.crypto.*    HTTPS 下载与 TLS 握手

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$launcherDir = Split-Path -Parent $scriptDir
$outDir = Join-Path $launcherDir "resources\runtime"

# ---------------------------------------------------------------------------
# 读取 JDK 的 release 文件，取主版本号
# ---------------------------------------------------------------------------
function Get-JdkMajor {
    param([string]$JdkHome)

    $release = Join-Path $JdkHome "release"
    if (-not (Test-Path $release)) { return 0 }

    $match = Select-String -Path $release -Pattern '^JAVA_VERSION="([^"]+)"' |
             Select-Object -First 1
    if ($null -eq $match) { return 0 }

    $version = $match.Matches[0].Groups[1].Value
    if ($version.StartsWith("1.")) { $version = $version.Substring(2) }

    $head = $version.Split(".")[0]
    try {
        return [int]$head
    } catch {
        return 0
    }
}

# ---------------------------------------------------------------------------
# 搜索指定主版本的 JDK
# ---------------------------------------------------------------------------
function Find-Jdk {
    param([int]$Major)

    # 1. 环境变量直接指定
    $fromEnv = [Environment]::GetEnvironmentVariable("NF_JDK$Major")
    if ($fromEnv -and (Test-Path (Join-Path $fromEnv "bin\jlink.exe"))) {
        return $fromEnv
    }

    # 2. JAVA_HOME 恰好是这个版本
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\jlink.exe"))) {
        if ((Get-JdkMajor -JdkHome $env:JAVA_HOME) -eq $Major) {
            return $env:JAVA_HOME
        }
    }

    # 3. 常规安装位置逐个扫描
    $roots = @(
        (Join-Path $env:ProgramFiles "Java"),
        (Join-Path $env:ProgramFiles "Eclipse Adoptium"),
        (Join-Path $env:ProgramFiles "Amazon Corretto"),
        (Join-Path $env:ProgramFiles "Zulu"),
        (Join-Path $env:ProgramFiles "Microsoft"),
        (Join-Path $env:ProgramFiles "BellSoft"),
        (Join-Path $env:ProgramFiles "Semeru"),
        (Join-Path $env:USERPROFILE ".jdks"),
        (Join-Path $env:USERPROFILE ".gradle\jdks"),
        (Join-Path $env:LOCALAPPDATA "Programs\Eclipse Adoptium")
    )

    foreach ($root in $roots) {
        if (-not $root -or -not (Test-Path $root)) { continue }

        foreach ($dir in (Get-ChildItem -Path $root -Directory)) {
            if (-not (Test-Path (Join-Path $dir.FullName "bin\jlink.exe"))) { continue }
            if ((Get-JdkMajor -JdkHome $dir.FullName) -eq $Major) {
                return $dir.FullName
            }
        }
    }

    return $null
}

# ---------------------------------------------------------------------------
# 生成精简 JRE 镜像，并自检模块是否齐全
# ---------------------------------------------------------------------------
function New-RuntimeImage {
    param(
        [string]$JavaHome,
        [int]$Major,
        [string]$Image
    )

    $jlink = Join-Path $JavaHome "bin\jlink.exe"
    if (-not (Test-Path $jlink)) {
        throw "未找到 jlink：$jlink"
    }

    $modules = @(Get-RuntimeModules -JavaHome $JavaHome)
    $moduleCsv = $modules -join ","

    if (Test-Path $Image) {
        Remove-Item -Path $Image -Recurse -Force
    }

    Write-Host "  jlink 正在生成 Java $Major 镜像..." -ForegroundColor Cyan
    & $jlink --add-modules $moduleCsv --compress=2 --strip-debug --no-header-files --no-man-pages --output $Image
    if ($LASTEXITCODE -ne 0) {
        throw "jlink 执行失败（Java $Major），退出码 $LASTEXITCODE"
    }

    # 自检：新镜像必须能启动，且包含全部必需模块
    $java = Join-Path $Image "bin\java.exe"
    if (-not (Test-Path $java)) {
        throw "镜像里没有 bin\java.exe：$Image"
    }

    $listed = & $java --list-modules
    if ($LASTEXITCODE -ne 0) {
        throw "镜像无法运行 java --list-modules（Java $Major）"
    }

    $present = @($listed | ForEach-Object { ($_ -split "@")[0].Trim() })
    $lack = @($modules | Where-Object { $present -notcontains $_ })
    if ($lack.Count -gt 0) {
        throw "镜像缺少必需模块：$($lack -join '、')"
    }

    Write-Host "  模块自检通过（$($modules.Count) 个）" -ForegroundColor Green
}

# ---------------------------------------------------------------------------
# 把镜像打包成 zip，顶层必须是 bin / lib / release
# ---------------------------------------------------------------------------
function New-RuntimeZip {
    param(
        [string]$Image,
        [string]$ZipPath
    )

    Add-Type -AssemblyName System.IO.Compression.FileSystem

    if (Test-Path $ZipPath) {
        Remove-Item -Path $ZipPath -Force
    }

    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $Image,
        $ZipPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $false)

    # 自检：解压后 RuntimeDeployer 会找 <目录>\bin\java.exe
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        $names = @($archive.Entries | ForEach-Object { $_.FullName })
    } finally {
        $archive.Dispose()
    }

    # PowerShell 5.1 的 .NET Framework 会把路径分隔符写成反斜杠，
    # PowerShell 7 写成正斜杠，两种都要认，否则 jre-17 生成后就会误判并中止
    $hasLauncher = @($names | Where-Object {
        $_ -eq "bin/java.exe" -or $_ -eq "bin\java.exe"
    }).Count -gt 0
    if (-not $hasLauncher) {
        throw "压缩包结构不正确，缺少 bin/java.exe：$ZipPath"
    }

    $sizeMB = [math]::Round((Get-Item $ZipPath).Length / 1MB, 2)
    $sha1 = (Get-FileHash -Path $ZipPath -Algorithm SHA1).Hash.ToLower()
    Write-Host "  已生成 $([System.IO.Path]::GetFileName($ZipPath))（$sizeMB MB，SHA-1 $sha1）" -ForegroundColor Green
}

# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------
if (-not (Test-Path $outDir)) {
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
}

if (-not $Jdk17) {
    $Jdk17 = Find-Jdk -Major 17
}
if (-not $Jdk21) {
    $Jdk21 = Find-Jdk -Major 21
}

if (-not $Jdk17) {
    throw "找不到 JDK 17，请用 -Jdk17 指定，或设置环境变量 NF_JDK17"
}
if (-not $Jdk21) {
    throw "找不到 JDK 21，请用 -Jdk21 指定，或设置环境变量 NF_JDK21"
}

Write-Host "JDK 17: $Jdk17"
Write-Host "JDK 21: $Jdk21"
Write-Host "输出目录: $outDir"

$tmpRoot = Join-Path $env:TEMP ("newfogl-runtime-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tmpRoot -Force | Out-Null

try {
    foreach ($target in @(
        @{ Name = "jre-17"; Major = 17; Jdk = $Jdk17 },
        @{ Name = "jre-21"; Major = 21; Jdk = $Jdk21 }
    )) {
        Write-Host "正在处理 $($target.Name)..." -ForegroundColor Yellow

        $image = Join-Path $tmpRoot $target.Name
        New-RuntimeImage -JavaHome $target.Jdk -Major $target.Major -Image $image
        New-RuntimeZip -Image $image -ZipPath (Join-Path $outDir ($target.Name + ".zip"))
    }
} finally {
    if (Test-Path $tmpRoot) {
        Remove-Item -Path $tmpRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Write-Host "全部完成。重新编译启动器即可把新的运行时打进 exe。" -ForegroundColor Cyan
