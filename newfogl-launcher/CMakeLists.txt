cmake_minimum_required(VERSION 3.20)

project(NewFogL VERSION 1.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# 告诉 CMake Qt 装在哪里（项目根目录下的 Qt\版本号\msvc2022_64）
if(NOT DEFINED CMAKE_PREFIX_PATH)
    set(CMAKE_PREFIX_PATH "${CMAKE_SOURCE_DIR}/../Qt/6.12.0/msvc2022_64")
endif()

# 寻找 Qt
find_package(Qt6 REQUIRED COMPONENTS Core Gui Widgets)
# 开启 Qt 自动化工具
set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)
set(CMAKE_AUTOUIC ON)

if(MSVC)
    add_compile_options(/utf-8)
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
    # 注意：我们把 main_cmd.cpp 故意排除在外，不影响编译
        src/ui/FramelessWindow.h
    src/ui/FramelessWindow.cpp
    src/ui/MainWindow.h
    src/ui/MainWindow.cpp
        src/ui/MainWindow.h
    src/ui/MainWindow.cpp
    src/ui/FramelessWindow.h
    src/ui/FramelessWindow.cpp
    src/ui/Sidebar.h
    src/ui/Sidebar.cpp
    src/ui/LogPanel.h
    src/ui/LogPanel.cpp
        src/ui/Sidebar.h
    src/ui/Sidebar.cpp
    src/ui/LogPanel.h
    src/ui/LogPanel.cpp
    src/ui/InstanceSelectPage.h
    src/ui/InstanceSelectPage.cpp
    src/ui/VersionSelectPage.h
    src/ui/VersionSelectPage.cpp
        src/ui/NFButton.h
    src/ui/NFButton.cpp
    src/ui/NFListWidget.h
    src/ui/NFListWidget.cpp
    src/ui/NFDialog.h
    src/ui/NFDialog.cpp
    src/ui/NFSwitch.h
    src/ui/NFSwitch.cpp

)

# 暂时不加 WIN32，保留控制台方便看输出，稳定后再加
add_executable(NewFogL ${SOURCES})

target_include_directories(NewFogL PRIVATE
    src
    third_party/nlohmann-json/include
)

target_link_libraries(NewFogL PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::Widgets
    shell32
    user32
    gdi32
    advapi32
)
# ============ 自动部署 Qt DLL ============
# 编译完成后，自动调用 windeployqt 复制所需的 DLL 到输出目录
if(WIN32)
    # 根据我们上面设置的 CMAKE_PREFIX_PATH，找到 windeployqt 的路径
    get_filename_component(QT_BIN_DIR "${CMAKE_PREFIX_PATH}/bin" ABSOLUTE)
    find_program(WINDEPLOYQT_EXE windeployqt HINTS "${QT_BIN_DIR}")

    if(WINDEPLOYQT_EXE)
        add_custom_command(TARGET NewFogL POST_BUILD
            COMMAND "${WINDEPLOYQT_EXE}"
                --no-translations
                --no-system-d3d-compiler
                --no-opengl-sw
                "$<TARGET_FILE:NewFogL>"
            COMMENT "正在自动复制 Qt 依赖库 (windeployqt)..."
        )
    else()
        message(WARNING "未找到 windeployqt，运行时可能会缺少 DLL")
    endif()
endif()