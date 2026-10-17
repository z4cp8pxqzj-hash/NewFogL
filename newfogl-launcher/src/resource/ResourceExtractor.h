#pragma once

#include <string>

/**
 * ResourceExtractor.h - 内嵌资源释放
 *
 * 文档依据：04 号文档（启动器开发文档）11.1 节、14 部分
 *
 * 职责：
 *   · 首次启动时释放启动器运行所需资源到 %TEMP%\NewFogL
 *   · 首次启动游戏时释放 JRE 和游戏核心到 .minecraft
 *
 * 不负责：
 *   · 版本比对（由 VersionChecker 负责）
 *   · 网络下载
 *
 * 依赖：
 *   · FileUtil - 目录复制
 *   · PathResolver - 路径推导
 *   · Logger - 日志
 *
 * 被依赖：
 *   · main 流程 - 阶段 0 初始化
 *
 * 说明：
 *   · 当前阶段为“从本地 resources 目录复制”的过渡实现
 *   · 预留了 extractFromRc 接口，未来改为从 exe 资源段读取
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ResourceExtractor {
    public:
        /**
         * 释放启动器 UI 运行所需资源到 %TEMP%\NewFogL
         *
         * 文档依据：04 号文档 14.1 节
         *
         * @param sourceDir 资源源目录（当前为 "resources/launcher"）
         * @return 成功返回 true
         */
        static bool extractLauncherResources(const std::string& sourceDir);

        /**
         * 释放游戏核心、加载器、JRE 到指定实例目录
         *
         * 文档依据：04 号文档 14.2 节
         *
         * @param instanceName 实例名
         * @param sourceDir 资源源根目录（包含 runtime/、minecraft/、loaders/）
         * @return 成功返回 true
         */
        static bool extractGameResources(const std::string& instanceName,
                                         const std::string& sourceDir);

    private:
        /**
         * 底层的目录复制逻辑
         *
         * @param src 源目录
         * @param dst 目标目录
         * @return 成功返回 true
         */
        static bool extractTo(const std::string& src, const std::string& dst);
    };

}