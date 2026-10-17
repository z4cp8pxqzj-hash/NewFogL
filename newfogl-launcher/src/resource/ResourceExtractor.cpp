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

        // 1. JRE 释放到 .minecraft 下的 runtime 目录
        std::string runtimeRoot = PathResolver::getRuntimeDir();
        extractTo(sourceDir + "\\runtime\\jre-17", runtimeRoot + "\\jre-17");
        extractTo(sourceDir + "\\runtime\\jre-21", runtimeRoot + "\\jre-21");

        // 2. 游戏核心释放到 instances 对应目录
        std::string instanceDir = PathResolver::getInstanceDir(instanceName);
        extractTo(sourceDir + "\\minecraft\\1.20.1", instanceDir);

        // 3. 加载器释放到 loaders 目录
        std::string loadersRoot = PathResolver::getNewFogLDir() + "\\loaders";
        extractTo(sourceDir + "\\loaders\\forge", loadersRoot + "\\forge");
        extractTo(sourceDir + "\\loaders\\neoforge", loadersRoot + "\\neoforge");
        extractTo(sourceDir + "\\loaders\\fabric", loadersRoot + "\\fabric");

        Logger::instance().info(kLogModule, "游戏资源释放完成");
        return true;
    }

}