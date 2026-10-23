#pragma once

#include <string>

/**
 * RuntimeDeployer.h - 内置运行环境释放
 *
 * 文档依据：01 架构文档 目录结构、04 号文档 启动流程
 *
 * 职责：
 *   · 首次运行时把内嵌的 jre-17.zip、jre-21.zip 释放到 <exe目录>\runtime
 *   · 已存在 bin\java.exe 时直接跳过，避免重复解压
 *
 * 不负责：
 *   · 生成压缩包（由 tools\prepare-runtime.ps1 完成）
 *   · Java 版本选择（由启动流程按用途决定）
 *
 * 依赖：
 *   · PathResolver::getRuntimeDir
 *   · ProcessLauncher（调用 tar.exe 解压）
 *   · Logger
 *
 * 被依赖：
 *   · main.cpp
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

class RuntimeDeployer {
public:
    /**
     * 确保 jre-17 与 jre-21 已部署
     *
     * @param error 失败原因
     * @return 成功或无需部署返回 true
     *
     * 注意事项：
     *   · 先解压到 <name>.tmp，确认 java.exe 存在后再整体改名，避免半成品
     *   · 未内置压缩包时只记录警告并放行，方便开发期直接用外部 runtime
     */
    static bool ensureDeployed(std::string& error);
};

}
