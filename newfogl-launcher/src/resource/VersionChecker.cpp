#include "resource/VersionChecker.h"

#include <windows.h>

#include <nlohmann/json.hpp>

#include "core/Constants.h"
#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * VersionChecker.cpp - 内嵌资源版本比对实现
 *
 * 文档依据：04 号文档（启动器开发文档）11.2 节
 *
 * 职责：
 *   · 用 GetTempPathA 拼路径
 *   · 用 nlohmann-json 读写 .version
 *
 * 依赖：
 *   · VersionChecker.h
 *   · FileUtil / Logger / Constants
 *   · <windows.h> / nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        // .version 里用到的 JSON 字段名
        // 文档依据：08 补充文档 8.3 节
        constexpr const char* kFieldExeVersion      = "exeVersion";
        constexpr const char* kFieldExtractedAt     = "extractedAt";
        constexpr const char* kFieldResourceVersion = "resourceVersion";

    }

    std::string VersionChecker::getVersionFilePath() {
        // GetTempPathA 返回的路径末尾带反斜杠
        char tempDir[MAX_PATH] = {};
        DWORD len = GetTempPathA(MAX_PATH, tempDir);
        if (len == 0 || len >= MAX_PATH) {
            Logger::instance().error(kLogModule,
                "VersionChecker 获取临时目录失败 (代码 "
                + std::to_string(GetLastError()) + ")");
            return "";
        }

        std::string path(tempDir);
        if (!path.empty() && path.back() != '\\') {
            path += '\\';
        }
        path += "NewFogL\\.version";
        return path;
    }

    bool VersionChecker::needsReExtract() {
        std::string path = getVersionFilePath();
        if (path.empty()) {
            return true;
        }

        // ---- 文件不存在 → 需要解压 ----
        if (!FileUtil::exists(path)) {
            Logger::instance().debug(kLogModule,
                ".version 不存在，需要解压: " + path);
            return true;
        }

        // ---- 读取内容 ----
        std::string content = FileUtil::readFile(path);
        if (content.empty()) {
            Logger::instance().warn(kLogModule,
                ".version 为空，需要解压: " + path);
            return true;
        }

        // ---- 解析 JSON ----
        try {
            nlohmann::json j = nlohmann::json::parse(content);

            if (!j.contains(kFieldResourceVersion)
                || !j[kFieldResourceVersion].is_string()) {
                Logger::instance().warn(kLogModule,
                    ".version 缺少 resourceVersion 字段，需要解压");
                return true;
            }

            std::string cached = j[kFieldResourceVersion].get<std::string>();
            if (cached != RESOURCE_VERSION) {
                Logger::instance().info(kLogModule,
                    ".version 版本不一致（缓存 " + cached
                    + "，当前 " + std::string(RESOURCE_VERSION)
                    + "），需要解压");
                return true;
            }

            Logger::instance().debug(kLogModule,
                ".version 版本一致，跳过解压");
            return false;

        } catch (const std::exception& e) {
            Logger::instance().warn(kLogModule,
                std::string(".version 解析失败，需要解压: ") + e.what());
            return true;
        }
    }

    bool VersionChecker::writeVersionFile(const std::string& exeVersion,
                                          const std::string& extractedAt,
                                          const std::string& resourceVersion) {
        std::string path = getVersionFilePath();
        if (path.empty()) {
            return false;
        }

        // 确保 %TEMP%\NewFogL\ 存在
        std::string dir = path.substr(0, path.find_last_of('\\'));
        if (!FileUtil::createDirectories(dir)) {
            Logger::instance().error(kLogModule,
                "VersionChecker 创建目录失败: " + dir);
            return false;
        }

        nlohmann::json j;
        j[kFieldExeVersion]      = exeVersion;
        j[kFieldExtractedAt]     = extractedAt;
        j[kFieldResourceVersion] = resourceVersion;

        if (!FileUtil::writeFile(path, j.dump(4, ' ', false))) {
            Logger::instance().error(kLogModule,
                "VersionChecker 写入失败: " + path);
            return false;
        }

        Logger::instance().debug(kLogModule,
            "VersionChecker 已写入: " + path);
        return true;
    }

}