#include "resource/VersionChecker.h"

#include <windows.h>

#include <nlohmann/json.hpp>

#include "core/Constants.h"
#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * VersionChecker.cpp - 内嵌资源版本比对实现
 *
 * 说明：
 *   · 版本文件固定位于 %TEMP%\NewFogL\.version
 *   · 临时目录用 GetTempPathA 获取，不读环境变量
 *   · 文件缺失、解析失败、版本不一致，一律按"需要解压"处理
 *
 * 文档依据：04 号文档（启动器开发文档）11.2 节
 *          08 补充文档 8 部分
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr const char* kLogModule       = "VersionChecker";
        constexpr const char* kResourceDirName = "NewFogL";
        constexpr const char* kVersionFileName = ".version";

        /**
         * 取上级目录
         *
         * @param path 文件路径
         * @return 目录路径；没有分隔符时返回空串
         */
        std::string parentDirOf(const std::string& path) {
            const std::string::size_type pos = path.find_last_of("\\/");
            if (pos == std::string::npos) return "";
            return path.substr(0, pos);
        }

    }

    std::string VersionChecker::getVersionFilePath() {
        char tempPath[MAX_PATH] = {0};
        const DWORD length = GetTempPathA(MAX_PATH, tempPath);
        if (length == 0) return "";

        std::string base(tempPath);
        if (!base.empty() && base.back() != '\\') {
            base += '\\';
        }

        return base + kResourceDirName + "\\" + kVersionFileName;
    }

    bool VersionChecker::needsReExtract() {
        const std::string path = getVersionFilePath();
        if (path.empty()) {
            Logger::instance().warn(kLogModule, "无法取得临时目录，按需要解压处理");
            return true;
        }

        if (!FileUtil::exists(path)) {
            Logger::instance().info(kLogModule, "版本文件不存在，需要解压: " + path);
            return true;
        }

        const std::string content = FileUtil::readFile(path);
        if (content.empty()) {
            Logger::instance().warn(kLogModule, "版本文件为空，需要重新解压: " + path);
            return true;
        }

        try {
            const nlohmann::json j = nlohmann::json::parse(content);

            std::string resourceVersion;
            if (j.contains("resourceVersion") && j["resourceVersion"].is_string()) {
                resourceVersion = j["resourceVersion"].get<std::string>();
            }

            if (resourceVersion != RESOURCE_VERSION) {
                Logger::instance().info(kLogModule,
                    "资源版本不一致（文件: " + resourceVersion
                    + "，当前: " + RESOURCE_VERSION + "），需要重新解压");
                return true;
            }

            return false;

        } catch (const std::exception&) {
            Logger::instance().warn(kLogModule, "版本文件解析失败，按需要解压处理");
            return true;
        }
    }

    bool VersionChecker::writeVersionFile(const std::string& exeVersion,
                                          const std::string& extractedAt,
                                          const std::string& resourceVersion) {
        const std::string path = getVersionFilePath();
        if (path.empty()) {
            Logger::instance().error(kLogModule, "无法取得临时目录，写入版本文件失败");
            return false;
        }

        const std::string dir = parentDirOf(path);
        if (!dir.empty()) {
            FileUtil::createDirectories(dir);
        }

        nlohmann::json j;
        j["exeVersion"]      = exeVersion;
        j["extractedAt"]     = extractedAt;
        j["resourceVersion"] = resourceVersion;

        const std::string content = j.dump(4, ' ', false);
        if (!FileUtil::writeFile(path, content)) {
            Logger::instance().error(kLogModule, "写入版本文件失败: " + path);
            return false;
        }

        Logger::instance().info(kLogModule, "版本文件已写入: " + path);
        return true;
    }

}