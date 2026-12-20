#include "resource/ResourceExtractor.h"

#include <windows.h>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"

/**
 * ResourceExtractor.cpp - 内嵌资源释放实现
 *
 * 文档依据：04 号文档（启动器开发文档）11.1 节
 *
 * 职责：
 *   · 使用 FileUtil 进行目录复制
 *
 * 依赖：
 *   · ResourceExtractor.h
 *   · PathResolver / FileUtil / Logger
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";

        // %TEMP%\NewFogL
        std::string getTempNfDir() {
            char tempDir[MAX_PATH] = {};
            GetTempPathA(MAX_PATH, tempDir);
            std::string path(tempDir);
            if (!path.empty() && path.back() == '\\') path.pop_back();
            return path + "\\NewFogL";
        }
    }

    bool ResourceExtractor::extractTo(const std::string& src, const std::string& dst) {
        if (!FileUtil::exists(src)) {
            Logger::instance().warn(kLogModule,
                "ResourceExtractor: 源目录不存在，跳过: " + src);
            return false;
        }
        
        if (!FileUtil::createDirectories(dst)) {
            Logger::instance().error(kLogModule,
                "ResourceExtractor: 目标目录创建失败: " + dst);
            return false;
        }

        return FileUtil::copyDirectory(src, dst);
    }

    bool ResourceExtractor::extractLauncherResources(const std::string& sourceDir) {
        Logger::instance().info(kLogModule, "开始释放启动器资源...");
        std::string targetDir = getTempNfDir();
        
        // 按照 04 号文档 14.1 节，资源包括 ui-framework, icons, lang, config
        // 这里为了通用性，直接将整个 sourceDir 复制过去
        if (!extractTo(sourceDir, targetDir)) {
            return false;
        }

        Logger::instance().info(kLogModule, "启动器资源释放完成");
        return true;
    }

    bool ResourceExtractor::extractGameResources(const std::string& instanceName,
                                                 const std::string& sourceDir) {
        Logger::instance().info(kLogModule, "开始释放游戏资源: " + instanceName);

        // M09-007 修复：此前逐个 extractTo 的返回值全部被忽略，恒返回
        // true，磁盘满/权限失败被吞掉。现在聚合结果：源不存在按可选
        // 资源跳过（保持原有警告日志），存在但复制失败则计数并整体
        // 返回 false，把失败条目完整报出来
        bool ok = true;
        int failures = 0;
        auto runExtract = [&](const char* label,
                              const std::string& src,
                              const std::string& dst) {
            if (!FileUtil::exists(src)) {
                // extractTo 自己会补一条 warn，这里不再重复
                return;
            }
            if (!extractTo(src, dst)) {
                ++failures;
                ok = false;
                Logger::instance().error(kLogModule,
                    std::string("游戏资源释放失败: ") + label + ": " + src
                    + " → " + dst);
            }
        };

        // 1. JRE 释放到 .minecraft 下的 runtime 目录
        std::string runtimeRoot = PathResolver::getRuntimeDir();
        runExtract("jre-17", sourceDir + "\\runtime\\jre-17",
                   runtimeRoot + "\\jre-17");
        runExtract("jre-21", sourceDir + "\\runtime\\jre-21",
                   runtimeRoot + "\\jre-21");

        // 2. 游戏核心释放到 instances 对应目录
        std::string instanceDir = PathResolver::getInstanceDir(instanceName);
        runExtract("minecraft", sourceDir + "\\minecraft\\1.20.1", instanceDir);

        // 3. 加载器释放到 loaders 目录
        std::string loadersRoot = PathResolver::getNewFogLDir() + "\\loaders";
        runExtract("forge", sourceDir + "\\loaders\\forge",
                   loadersRoot + "\\forge");
        runExtract("neoforge", sourceDir + "\\loaders\\neoforge",
                   loadersRoot + "\\neoforge");
        runExtract("fabric", sourceDir + "\\loaders\\fabric",
                   loadersRoot + "\\fabric");

        if (!ok) {
            Logger::instance().error(kLogModule,
                "游戏资源释放存在失败条目，共 " + std::to_string(failures) + " 个");
            return false;
        }

        Logger::instance().info(kLogModule, "游戏资源释放完成");
        return true;
    }

}