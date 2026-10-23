#pragma once

#include <string>

/**
 * PathResolver.h - 路径推导
 *
 * 文档依据：04 号文档（启动器开发文档）5.4 节
 *
 * 职责：
 *   · 定位 exe 所在目录
 *   · 推导 .minecraft 及所有子目录
 *   · 推导 NewFogL 配置目录及其下所有子目录
 *   · 推导特定实例的目录
 *
 * 不负责：
 *   · 创建目录（由调用方负责）
 *   · 校验目录是否存在（由调用方负责）
 *   · 读写配置文件（由 Config / InstanceManager 负责）
 *
 * 依赖：
 *   · Constants.h - 目录名常量与路径分隔符
 *
 * 被依赖：
 *   · main.cpp - 启动时打印关键路径
 *   · 后续所有需要文件路径的模块
 *
 * 说明：
 *   · 纯静态方法，无需实例化
 *   · 所有路径以 exe 目录为基准，不写死盘符
 *   · 路径统一用反斜杠
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class PathResolver {
    public:
        // ============ 基准 ============
        // 当前进程 exe 所在目录（不含尾部反斜杠）
        static std::string getExeDir();

        // .minecraft 目录（与 exe 同级，即 exe 目录本身）
        static std::string getMcDir();

        // ============ .minecraft 下的子目录 ============
        static std::string getVersionsDir();
        static std::string getNewFogLDir();
        static std::string getLibrariesDir();
        static std::string getAssetsDir();
        static std::string getRuntimeDir();

        // ============ NewFogL 下的子目录 ============
        static std::string getConfigPath();
        static std::string getInstancesDir();
        static std::string getModsDir();
        static std::string getCacheDir();
        static std::string getSharedDir();
        static std::string getExportsDir();
        static std::string getImportsDir();
        static std::string getLogsDir();
        static std::string getScriptsDir();
        static std::string getBackgroundsDir();

        // ============ 特定实例的目录 ============
        static std::string getInstanceDir(const std::string& name);
        static std::string getInstanceConfigPath(const std::string& name);
        static std::string getInstanceCacheDir(const std::string& name);
        static std::string getInstanceModsDir(const std::string& name);
        static std::string getInstanceLogDir(const std::string& name);

    private:
        // 拼接路径，自动补反斜杠
        static std::string join(const std::string& base,
                                const std::string& sub);
    };

}