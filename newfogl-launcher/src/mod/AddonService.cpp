#include "mod/AddonService.h"

#include "mod/ModrinthClient.h"
#include "net/FileDownloader.h"

#include <algorithm>

/**
 * AddonService.cpp - Mod 下载统一门面实现
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 把搜索与版本查询转发给 ModrinthClient
 *   · 生成安全的保存路径并调用 FileDownloader
 *
 * 依赖：
 *   · ModrinthClient
 *   · net/FileDownloader
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    const Addons::File* Addons::Version::primaryFile() const {
        if (files.empty()) {
            return nullptr;
        }
        for (const Addons::File& file : files) {
            if (file.primary) {
                return &file;
            }
        }
        return &files.front();
    }

    namespace AddonService {

        namespace {

            /**
             * 从文件名里去掉路径与非法字符
             *
             * Modrinth 返回的文件名一般已经是纯文件名，这里仍做一次收敛，
             * 防止异常响应把文件写到 mods 目录之外
             *
             * @param filename 原始文件名
             * @return 只含文件名的安全版本；为空时返回 mod.jar
             */
            std::string safeFilename(const std::string& filename) {
                std::string name;
                for (char c : filename) {
                    if (c == '\\' || c == '/' || c == ':' || c == '*' || c == '?'
                            || c == '"' || c == '<' || c == '>' || c == '|') {
                        continue;
                    }
                    name += c;
                }
                return name.empty() ? std::string("mod.jar") : name;
            }

        }

        bool search(const Addons::Query& query, Addons::Results& out) {
            return ModrinthClient::search(query, out);
        }

        bool fetchVersions(const std::string& projectId,
                           const std::string& gameVersion,
                           const std::string& loader,
                           Addons::Versions& out) {
            return ModrinthClient::fetchVersions(projectId, gameVersion, loader, out);
        }

        bool download(const Addons::File& file,
                      const std::string& modsDir,
                      const std::function<void(const DownloadProgress&)>& progress,
                      std::string& savePath,
                      std::string& error) {
            savePath.clear();
            error.clear();

            if (file.url.empty()) {
                error = "文件没有下载地址";
                return false;
            }

            savePath = modsDir + "\\" + safeFilename(file.filename);

            DownloadTask task;
            task.url = file.url;
            task.savePath = savePath;
            task.size = file.size;
            task.sha1 = file.sha1;

            if (!FileDownloader::download(task, progress, error)) {
                savePath.clear();
                return false;
            }
            return true;
        }

    }
}
