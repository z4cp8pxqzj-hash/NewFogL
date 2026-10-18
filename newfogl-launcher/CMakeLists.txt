cmake_minimum_required(VERSION 3.20)

project(NewFogL VERSION 1.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# 静态编译的 Qt 6.12.0 装在仓库内的 Qt/6.12.0-static/
# 换成静态 Qt 后不再需要 windeployqt：所有 Qt 代码都会链进 exe，旁边没有任何 Qt DLL 可拷
if(NOT DEFINED CMAKE_PREFIX_PATH)
    set(CMAKE_PREFIX_PATH "${CMAKE_SOURCE_DIR}/../Qt/6.12.0-static")
endif()

find_package(Qt6 REQUIRED COMPONENTS Core Gui Widgets)

set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)
set(CMAKE_AUTOUIC ON)

if(MSVC)
    add_compile_options(/utf-8)

    # Release 体积优化：/GL 全程序优化 + /LTCG 链接期优化，
    # 让链接器能折叠重复代码、丢掉没被调用的函数
    add_compile_options($<$<CONFIG:Release>:/GL>)
    add_link_options($<$<CONFIG:Release>:/LTCG>)
endif()

set(SOURCES
    src/main.cpp
    
    src/core/Constants.h
    src/core/Logger.h
    src/core/Logger.cpp
    src/core/PathResolver.h
    src/core/PathResolver.cpp
    src/core/Config.h
    src/core/Config.cpp
    
    src/fs/FileUtil.h
    src/fs/FileUtil.cpp
    src/fs/HardLink.h
    src/fs/HardLink.cpp
    src/fs/FileLock.h
    src/fs/FileLock.cpp
    src/fs/Junction.h
    src/fs/Junction.cpp
    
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
    
    src/pack/PackManifest.h
    src/pack/ManifestValidator.h
    src/pack/ManifestValidator.cpp
    src/pack/PackExporter.h
    src/pack/PackExporter.cpp
    src/pack/PackImporter.h
    src/pack/PackImporter.cpp
    
    src/app/LaunchFlow.h
    src/app/LaunchFlow.cpp
    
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
    src/ui/NFDialog.h
    src/ui/NFDialog.cpp
    src/ui/ModManagePage.h
    src/ui/ModManagePage.cpp
    src/ui/ExportPage.h
    src/ui/ExportPage.cpp

)

add_executable(NewFogL ${SOURCES})

target_include_directories(NewFogL PRIVATE
    src
    third_party/nlohmann-json/include
    "${CMAKE_PREFIX_PATH}/include/QtCore/${Qt6Core_VERSION}"
)

target_link_libraries(NewFogL PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::Widgets
    # 静态 Qt 不会自动挂插件，这两条必须显式链上：
    # 前者是 Windows 平台插件（少了它一启动就闪退），
    # 后者是原生 Windows 外观（少了它会退回 Fusion 风格）
    Qt6::QWindowsIntegrationPlugin
    Qt6::QModernWindowsStylePlugin
    shell32
    user32
    gdi32
    advapi32
)