cmake_minimum_required(VERSION 3.20)

project(NewFogL VERSION 1.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 告诉 MSVC 源文件是 UTF-8，避免中文注释被按 GBK 错读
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
    src/guardian/CrashDetector.h
    src/guardian/CrashDetector.cpp
    src/process/ProcessScanner.h
    src/process/ProcessScanner.cpp
    src/ipc/StateParser.h
    src/ipc/StateParser.cpp
    src/ipc/LogForwarder.h
    src/ipc/LogForwarder.cpp
    src/guardian/CrashAnalyzer.h
    src/guardian/CrashAnalyzer.cpp
    src/resource/VersionChecker.h
    src/resource/VersionChecker.cpp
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
    src/ipc/RulesParser.h
    src/ipc/RulesParser.cpp
    src/app/LaunchFlow.h
    src/app/LaunchFlow.cpp
    src/resource/ResourceExtractor.h
    src/resource/ResourceExtractor.cpp
)

add_executable(NewFogL ${SOURCES})

target_include_directories(NewFogL PRIVATE
    src
    third_party/nlohmann-json/include
)