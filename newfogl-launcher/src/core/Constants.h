#pragma once

/**
 * Constants.h - 常量定义
 *
 * 文档依据：04 号文档（启动器开发文档）5.1 节
 *
 * 职责：
 *   · 集中定义项目里的常量
 *   · 版本号、Java 版本、游戏版本、目录名、超时、日志轮转等
 *
 * 说明：
 *   · 只定义常量，不含任何函数和类
 *   · 纯头文件，无需 .cpp
 *   · 头文件保护用 #pragma once
 */

namespace NewFogL {

    // ============ 项目版本 ============
    constexpr const char* VERSION = "1.0.0";
    constexpr const char* INTERFACE_VERSION = "1.0.0";

    // ============ Java 版本 ============
    // 加载器运行在 Java 21，游戏运行在 Java 17
    constexpr int JAVA_VERSION_LOADER = 21;
    constexpr int JAVA_VERSION_GAME = 17;

    // ============ 游戏版本 ============
    constexpr const char* GAME_VERSION = "1.20.1";

    // ============ 三大加载器版本 ============
    constexpr const char* FORGE_VERSION = "47.4.26";
    constexpr const char* NEOFORGE_VERSION = "47.1.100";
    constexpr const char* FABRIC_LOADER_VERSION = "0.15.11";
    constexpr const char* FABRIC_API_VERSION = "0.92.12+1.20.1";

    // ============ 目录名（相对 .minecraft） ============
    constexpr const char* DIR_VERSIONS = "versions";
    constexpr const char* DIR_NEWFOGL = "NewFogL";
    constexpr const char* DIR_LIBRARIES = "libraries";
    constexpr const char* DIR_ASSETS = "assets";
    constexpr const char* DIR_RUNTIME = "runtime";

    // ============ 路径分隔符 ============
    constexpr const char* PATH_SEP = "\\";

    // ============ 日志轮转 ============
    // 单文件 10 MB，保留 5 个历史
    constexpr unsigned long long LOG_MAX_SIZE = 10ULL * 1024 * 1024;
    constexpr int LOG_MAX_HISTORY = 5;

    // ============ 超时（毫秒） ============
    constexpr int PROCESS_WAIT_TIMEOUT_MS = 30000;
    constexpr int FILE_LOCK_CHECK_INTERVAL_MS = 500;
        // ============ 资源版本 ============
    // 内嵌资源（图标、语言、配置模板）的版本号
    // 用于 %TEMP%\NewFogL\.version 比对，变更则触发重新解压
    // 文档依据：08 补充文档 8.3 节
    constexpr const char* RESOURCE_VERSION = "20261015";
}