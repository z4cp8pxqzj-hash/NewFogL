cmake_minimum_required(VERSION 3.20)

project(NewFogL VERSION 1.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(NOT DEFINED CMAKE_PREFIX_PATH)
    set(CMAKE_PREFIX_PATH "${CMAKE_SOURCE_DIR}/../Qt/6.12.0-static")
endif()

find_package(Qt6 REQUIRED COMPONENTS Core Gui Widgets)

set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)
set(CMAKE_AUTOUIC ON)

if(MSVC)
    add_compile_options(/utf-8)
    add_compile_options($<$<CONFIG:Release>:/GL>)
    add_link_options($<$<CONFIG:Release>:/LTCG>)
    # 内嵌的 runtime jre 资源会生成超大的 qrc_nfruntime.cpp C 数组，
    # 提升 cl 内存分配上限，避免 CI 编译时 C1060 编译器堆空间不足。
    add_compile_options($<$<CONFIG:Release>:/Zm2000>)
endif()

set(SOURCES
    src/main.cpp

    src/core/Constants.h
    src/core/Logger.h
    src/core/Logger.cpp
    src/core/PathResolver.h
    src/core/PathResolver.cpp
    src/core/RuntimeDeployer.h
    src/core/RuntimeDeployer.cpp
    src/core/RuntimeCatalog.h
    src/core/RuntimeCatalog.cpp
    src/core/Config.h
    src/core/Config.cpp
    src/core/Sha1.h
    src/core/Sha1.cpp

    src/auth/TokenCrypto.h
    src/auth/TokenCrypto.cpp
    src/auth/AuthService.h
    src/auth/AuthService.cpp
    src/auth/MicrosoftAuth.h
    src/auth/MicrosoftAuth.cpp

       src/net/HttpClient.h
    src/net/HttpClient.cpp
    src/net/FileDownloader.h
    src/net/FileDownloader.cpp
    src/net/WinHttpProxy.h

    src/mod/AddonTypes.h
    src/mod/ModrinthClient.h
    src/mod/ModrinthClient.cpp
    src/mod/AddonService.h
    src/mod/AddonService.cpp

    src/resource/GameDownloader.h
    src/resource/GameDownloader.cpp
    src/fs/FileUtil.h
    src/fs/FileUtil.cpp
    src/fs/HardLink.h
    src/fs/HardLink.cpp
    src/fs/FileLock.h
    src/fs/FileLock.cpp
    src/fs/Junction.h
    src/fs/Junction.cpp
    src/fs/InstanceRunLock.h
    src/fs/InstanceRunLock.cpp

    src/process/ProcessKiller.h
    src/process/ProcessKiller.cpp
    src/process/ProcessMonitor.h
    src/process/ProcessMonitor.cpp
    src/process/ProcessLauncher.h
    src/process/ProcessLauncher.cpp
    src/process/ProcessScanner.h
    src/process/ProcessScanner.cpp

    src/guardian/CrashDetector.h
    src/guardian/CrashDetector.cpp
    src/guardian/CrashAnalyzer.h
    src/guardian/CrashAnalyzer.cpp

    src/ipc/StateParser.h
    src/ipc/StateParser.cpp
    src/ipc/LogForwarder.h
    src/ipc/LogForwarder.cpp
    src/ipc/RulesParser.h
    src/ipc/RulesParser.cpp
    src/ipc/MultiVersionReport.h
    src/ipc/MultiVersionReport.cpp

    src/resource/VersionChecker.h
    src/resource/VersionChecker.cpp
    src/resource/ResourceExtractor.h
    src/resource/ResourceExtractor.cpp
    src/resource/ModJarReader.h
    src/resource/ModJarReader.cpp

    src/instance/InstanceConfig.h
    src/instance/InstanceConfig.cpp
    src/instance/InstanceManager.h
    src/instance/InstanceManager.cpp
    src/instance/JunctionSync.h
    src/instance/JunctionSync.cpp
    src/instance/InstallerFetcher.h
    src/instance/InstallerFetcher.cpp

    src/pack/PackManifest.h
    src/pack/ManifestValidator.h
    src/pack/ManifestValidator.cpp
    src/pack/PackExporter.h
    src/pack/PackExporter.cpp
    src/pack/PackImporter.h
    src/pack/PackImporter.cpp

    src/app/LaunchFlow.h
    src/app/LaunchFlow.cpp
    src/app/Daemon.h
    src/app/Daemon.cpp

    src/ui/NFTheme.h
    src/ui/NFTheme.cpp
    src/ui/FramelessWindow.h
    src/ui/FramelessWindow.cpp
    src/ui/MainWindow.h
    src/ui/MainWindow.cpp
    src/ui/Sidebar.h
    src/ui/Sidebar.cpp
    src/ui/LogPanel.h
    src/ui/LogPanel.cpp
    src/ui/VersionSelectPage.h
    src/ui/VersionSelectPage.cpp
    src/ui/InstanceSettingsPage.h
    src/ui/InstanceSettingsPage.cpp
    src/ui/NFButton.h
    src/ui/NFButton.cpp
    src/ui/NFListWidget.h
    src/ui/NFListWidget.cpp
    src/ui/NFSwitch.h
    src/ui/NFSwitch.cpp
    src/ui/NFDialogShell.h
    src/ui/NFDialogShell.cpp
    src/ui/NFDialog.h
    src/ui/NFDialog.cpp
    src/ui/MultiVersionDialog.h
    src/ui/MultiVersionDialog.cpp
    src/ui/ModManagePage.h
    src/ui/ModManagePage.cpp
    src/ui/ModBrowserPage.h
    src/ui/ModBrowserPage.cpp
    src/ui/ExportPage.h
    src/ui/ExportPage.cpp
    src/ui/SettingsPage.h
    src/ui/SettingsPage.cpp
    src/ui/LoginDialog.h
    src/ui/LoginDialog.cpp
    src/auth/AvatarLoader.h
    src/auth/AvatarLoader.cpp
    src/ui/InstanceWidgets.h
    src/java/JavaScanner.h
    src/java/JavaScanner.cpp
    src/java/JavaResolver.h
    src/java/JavaResolver.cpp
    src/java/JavaModules.h
    src/java/JavaModules.cpp

)

add_executable(NewFogL ${SOURCES})

# 内置运行环境：纯 zip，启动时由 RuntimeDeployer 解压到 runtime。
# 不写注册表、不改环境变量，来源是官方安装包解包后用 jlink 生成的干净运行时。
#
# 用 BIG_RESOURCES 而不是普通 qt_add_resources：
# 普通方式会把 zip 展开成几十 MB 的 C 数组初始化器写进 .cpp，
# MSVC 编译这类巨型聚合初始化时会报 C1060（编译器堆空间不足），
# 拆成多个 qrc 也只是把 3.9MB 的数组换个文件继续炸。
# BIG_RESOURCES 改用 rcc 生成独立二进制 .rcc 并放进单独的目标文件，
# 不再产生巨型 C 数组，编译期内存占用与 zip 体积无关。
# 资源路径仍是 :/runtime/<name>.zip，RuntimeDeployer 无需改动。
set(NF_RUNTIME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/resources/runtime")
set(NF_RUNTIME_ZIPS "")
foreach(zip_name jre-17.zip jre-21.zip)
    set(zip_path "${NF_RUNTIME_DIR}/${zip_name}")
    if(EXISTS "${zip_path}")
        list(APPEND NF_RUNTIME_ZIPS "${zip_path}")
    endif()
endforeach()

# 内置运行环境：纯 zip，启动时由 RuntimeDeployer 解压到 runtime。
# 不写注册表、不改环境变量，来源是官方安装包解包后用 jlink 生成的干净运行时。
# 每个 zip 单独生成一个 qrc 编译单元：两个 50~60MB 的压缩包若合进同一个
# qrc_nfruntime.cpp，MSVC 编译时会报 C1060（编译器堆空间不足）。
# 拆开后资源路径仍是 :/runtime/<name>.zip，RuntimeDeployer 无需改动。
set(NF_RUNTIME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/resources/runtime")
set(NF_RUNTIME_ZIPS "")
foreach(zip_name jre-17.zip jre-21.zip)
    set(zip_path "${NF_RUNTIME_DIR}/${zip_name}")
    if(EXISTS "${zip_path}")
        list(APPEND NF_RUNTIME_ZIPS "${zip_path}")
    endif()
endforeach()

if(NF_RUNTIME_ZIPS)
    set(NF_RUNTIME_QRC_SOURCES "")
    foreach(zip_path ${NF_RUNTIME_ZIPS})
        get_filename_component(zip_name "${zip_path}" NAME_WE)
        string(REGEX REPLACE "[^A-Za-z0-9]" "" res_name "${zip_name}")
        qt_add_resources(NewFogL "nfruntime_${res_name}"
            PREFIX "/runtime"
            BASE "${NF_RUNTIME_DIR}"
            FILES "${zip_path}")
        list(APPEND NF_RUNTIME_QRC_SOURCES
            "${CMAKE_CURRENT_BINARY_DIR}/.qt/rcc/qrc_nfruntime_${res_name}.cpp")
    endforeach()
    # 单个 qrc cpp 仍有 3.9MB 的 C 数组，MSVC 默认堆栈不够，单独降到 /Ob0
    # 并关掉内联，明显降低这类巨型聚合初始化的编译内存占用
    set_source_files_properties(${NF_RUNTIME_QRC_SOURCES} PROPERTIES
        COMPILE_OPTIONS "/Ob0;/Zo-"
        SKIP_PRECOMPILE_HEADERS ON)
    message(STATUS "内置运行环境: ${NF_RUNTIME_ZIPS}")
else()
    message(STATUS "未找到 runtime 压缩包，跳过内置（可用 tools/prepare-runtime.ps1 生成）")
endif()

# 内置加载器：把 newfog-loader.jar 打进 exe，首次启动由 RuntimeDeployer 释放到 NewFogL\core
set(NF_LOADER_JAR "${CMAKE_CURRENT_SOURCE_DIR}/resources/loader/newfog-loader.jar")
if(EXISTS "${NF_LOADER_JAR}")
    qt_add_resources(NewFogL "nfloader"
        PREFIX "/loader"
        BASE "${CMAKE_CURRENT_SOURCE_DIR}/resources/loader"
        FILES "${NF_LOADER_JAR}")
    message(STATUS "内置加载器: ${NF_LOADER_JAR}")
else()
    message(STATUS "未找到加载器 jar，跳过内置（可用 textNewFogL-jar.bat 生成）")
endif()

# 内置依赖模组：Fabric API 等随 exe 发布，启动 Fabric 实例时释放到实例 mods 目录
set(NF_MODS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/resources/mods")
file(GLOB NF_BUNDLED_MODS CONFIGURE_DEPENDS "${NF_MODS_DIR}/*.jar")
if(NF_BUNDLED_MODS)
    qt_add_resources(NewFogL "nfmods"
        PREFIX "/mods"
        BASE "${NF_MODS_DIR}"
        FILES ${NF_BUNDLED_MODS})
    message(STATUS "内置依赖模组: ${NF_BUNDLED_MODS}")
else()
    message(STATUS "未找到内置依赖模组，跳过")
endif()

# 内置安装器：三家加载器的官方安装器随 exe 发布，首次安装时由
# instance/InstallerFetcher 释放到 NewFogL\installers；缺失时才走在线下载
set(NF_INSTALLER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/resources/installers")
file(GLOB NF_BUNDLED_INSTALLERS CONFIGURE_DEPENDS "${NF_INSTALLER_DIR}/*.jar")
if(NF_BUNDLED_INSTALLERS)
    qt_add_resources(NewFogL "nfinstallers"
        PREFIX "/installers"
        BASE "${NF_INSTALLER_DIR}"
        FILES ${NF_BUNDLED_INSTALLERS})
    message(STATUS "内置安装器: ${NF_BUNDLED_INSTALLERS}")
else()
    message(STATUS "未找到内置安装器，跳过（运行时改为在线下载）")
endif()

target_include_directories(NewFogL PRIVATE
    src
    third_party/nlohmann-json/include
    "${CMAKE_PREFIX_PATH}/include/QtCore/${Qt6Core_VERSION}"
)

target_link_libraries(NewFogL PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::Widgets
    Qt6::QWindowsIntegrationPlugin
    Qt6::QModernWindowsStylePlugin
    shell32
    user32
    gdi32
    advapi32
    winhttp
    crypt32
    psapi
)

if(MSVC)
    # Windows 子系统：双击 exe 不再附带黑色控制台窗口
    # 入口仍用 mainCRTStartup，由 CRT 调用 main()，无需另写 WinMain
    target_link_options(NewFogL PRIVATE /SUBSYSTEM:WINDOWS /ENTRY:mainCRTStartup)
endif()