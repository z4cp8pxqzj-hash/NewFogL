#include "resource/GameDownloader.h"

#include <filesystem>
#include <fstream>
#include <vector>
#include <algorithm>

#include <windows.h>

#include <nlohmann/json.hpp>

#include "core/Config.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "net/FileDownloader.h"
#include "net/HttpClient.h"

/**
 * GameDownloader.cpp - Minecraft 原版核心下载实现
 *
 * 说明：
 *   · 版本清单与 asset 索引走 HttpClient（小文件直接读进内存）
 *   · 客户端 jar、libraries、assets 对象走 FileDownloader（流式 + SHA-1）
 *   · 版本 json 先落盘，后续下载中断也能从断点继续
 *   · 全部使用 Mojang 官方端点，不使用任何镜像
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr const char* kLogModule   = "GameDownloader";
        constexpr const char* kManifestUrl =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
        constexpr const char* kAssetBase   =
            "https://resources.download.minecraft.net/";
        constexpr const char* kGameVersion = "1.20.1";

        /**
         * UTF-8 路径转宽字符
         *
         * @param path UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         *
         * 注意事项：
         *   · 版本 json 位于 versions/{实例名} 下，实例名允许中文；
         *     窄字符串直接构造 path 会得到乱码路径
         */
        std::wstring utf8ToWide(const std::string& path) {
            if (path.empty()) return L"";

            const int size = MultiByteToWideChar(
                CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                                result.data(), size);
            return result;
        }

        /**
         * UTF-8 路径转 std::filesystem::path
         *
         * @param path UTF-8 编码的路径
         * @return 可安全操作中文路径的对象
         */
        std::filesystem::path toPath(const std::string& path) {
            return std::filesystem::path(utf8ToWide(path));
        }

        /**
         * 判断库是否适用于当前平台（Windows x64）
         *
         * 规则语义：最后一条匹配的 rule 决定是否允许
         *
         * @param lib 库对象
         * @return 允许返回 true
         */
        bool rulesAllow(const nlohmann::json& lib) {
            if (!lib.contains("rules") || !lib["rules"].is_array()) {
                return true;
            }

            bool allow = false;
            for (const auto& rule : lib["rules"]) {
                if (!rule.is_object()) continue;

                bool match = true;
                if (rule.contains("os") && rule["os"].is_object()) {
                    const auto& os = rule["os"];
                    if (os.contains("name") && os["name"].is_string()) {
                        if (os["name"].get<std::string>() != "windows") {
                            match = false;
                        }
                    }
                    if (os.contains("arch") && os["arch"].is_string()) {
                        // 本项目只发布 64 位版本，32 位专用库一律跳过
                        if (os["arch"].get<std::string>() == "x86") {
                            match = false;
                        }
                    }
                }

                if (match) {
                    allow = (rule.value("action", std::string("allow")) == "allow");
                }
            }
            return allow;
        }

        /**
         * 展开 natives 键里的 ${arch} 占位符
         *
         * @param raw 原始键，如 natives-windows-${arch}
         * @return 展开后的键
         */
        std::string nativeKey(const std::string& raw) {
            std::string key = raw;
            const std::string token = "${arch}";
            const std::string::size_type pos = key.find(token);
            if (pos != std::string::npos) {
                key.replace(pos, token.size(), "64");
            }
            return key;
        }

        /**
         * 检查路径中是否含有上跳段（..）
         *
         * @param path 待检查路径
         * @return 含有上跳段返回 true
         *
         * 注意事项：
         *   · 库与资源的相对路径来自远端 JSON，可能被篡改；
         *     含 .. 的路径会写到实例目录之外，必须丢弃
         */
        bool hasPathEscape(const std::string& path) {
            std::string normalized = path;
            std::replace(normalized.begin(), normalized.end(), '\\', '/');

            size_t start = 0;
            while (start <= normalized.size()) {
                size_t end = normalized.find('/', start);
                if (end == std::string::npos) end = normalized.size();

                if (normalized.compare(start, end - start, "..") == 0) {
                    return true;
                }
                start = end + 1;
            }
            return false;
        }

        /**
         * 追加一个下载任务
         *
         * @param tasks 任务列表
         * @param url   下载地址
         * @param path  保存路径
         * @param sha1  期望的 SHA-1
         * @param size  文件大小
         */
        void addTask(std::vector<DownloadTask>& tasks,
                     const std::string& url,
                     const std::string& path,
                     const std::string& sha1,
                     long long size) {
            if (url.empty() || path.empty()) return;

            // 远端元数据不可信：路径含上跳段时直接丢弃
            if (hasPathEscape(path)) return;

            DownloadTask task;
            task.url      = url;
            task.savePath = path;
            task.sha1     = sha1;
            task.size     = size;
            tasks.push_back(task);
        }

        /**
         * 写入文本文件（自动建父目录）
         *
         * @param path    目标路径
         * @param content 内容
         * @param error   失败原因
         * @return 成功返回 true
         */
        bool writeText(const std::string& path,
                       const std::string& content,
                       std::string& error) {
            std::error_code ec;
            const std::filesystem::path fsPath = toPath(path);
            std::filesystem::create_directories(fsPath.parent_path(), ec);

            std::ofstream out(fsPath, std::ios::binary | std::ios::trunc);
            if (!out.is_open()) {
                error = "无法写入文件: " + path;
                return false;
            }

            out.write(content.data(), static_cast<std::streamsize>(content.size()));
            out.close();
            if (!out.good()) {
                error = "写入文件失败: " + path;
                return false;
            }
            return true;
        }

    }

    bool GameDownloader::downloadVanilla(const std::string& instanceName,
                                         const Progress& progress,
                                         std::string& error) {
        // 登录态检查：未登录不允许下载游戏本体
        GlobalConfig cfg = Config::loadGlobal(PathResolver::getConfigPath());
        if (!Config::hasLoggedInAccount(cfg)) {
            error = "未登录正版账号，无法下载游戏本体。";
            return false;
        }

        const std::string mcDir        = PathResolver::getMcDir();
        const std::string instanceDir  = PathResolver::getInstanceDir(instanceName);
        const std::string librariesDir = mcDir + "/libraries";
        const std::string assetsDir    = mcDir + "/assets";

        Logger::instance().info(kLogModule,
            "开始下载 " + std::string(kGameVersion) + " 到实例: " + instanceName);

        // 1. 版本清单
        HttpResponse manifest = HttpClient::get(kManifestUrl);
        if (!manifest.ok()) {
            error = "获取版本清单失败（HTTP "
                  + std::to_string(manifest.statusCode) + "）。" + manifest.error;
            return false;
        }

        std::string versionUrl;
        try {
            const nlohmann::json j = nlohmann::json::parse(manifest.body);
            if (j.contains("versions") && j["versions"].is_array()) {
                for (const auto& v : j["versions"]) {
                    if (v.value("id", "") == kGameVersion) {
                        versionUrl = v.value("url", "");
                        break;
                    }
                }
            }
        } catch (const std::exception&) {
            error = "版本清单无法解析。";
            return false;
        }

        if (versionUrl.empty()) {
            error = "版本清单中找不到 " + std::string(kGameVersion) + "。";
            return false;
        }

        // 2. 版本 json
        HttpResponse versionResp = HttpClient::get(versionUrl);
        if (!versionResp.ok()) {
            error = "获取版本 json 失败（HTTP "
                  + std::to_string(versionResp.statusCode) + "）。";
            return false;
        }

        nlohmann::json version;
        try {
            version = nlohmann::json::parse(versionResp.body);
        } catch (const std::exception&) {
            error = "版本 json 无法解析。";
            return false;
        }

        // 版本 json 先落盘，便于后续启动与断点续传
        if (!writeText(instanceDir + "/" + kGameVersion + ".json",
                       versionResp.body, error)) {
            return false;
        }

        std::vector<DownloadTask> tasks;
        long long totalBytes = 0;
        long long indexBytes = 0;
        int       extraFiles = 0;

        // 3. 客户端 jar
        if (version.contains("downloads") && version["downloads"].is_object()) {
            const auto& downloads = version["downloads"];
            if (downloads.contains("client") && downloads["client"].is_object()) {
                const auto& client = downloads["client"];
                addTask(tasks,
                        client.value("url", ""),
                        instanceDir + "/" + kGameVersion + ".jar",
                        client.value("sha1", ""),
                        client.value("size", 0LL));
            }
        }

        // 4. asset 索引与对象
        if (version.contains("assetIndex") && version["assetIndex"].is_object()) {
            const auto& index = version["assetIndex"];
            const std::string indexUrl = index.value("url", "");
            const std::string indexId  = index.value("id", "");

            if (indexUrl.empty() || indexId.empty()) {
                error = "版本 json 缺少 assetIndex 信息。";
                return false;
            }

            HttpResponse indexResp = HttpClient::get(indexUrl);
            if (!indexResp.ok()) {
                error = "获取 asset 索引失败（HTTP "
                      + std::to_string(indexResp.statusCode) + "）。";
                return false;
            }

            const std::string indexPath = assetsDir + "/indexes/" + indexId + ".json";
            if (!writeText(indexPath, indexResp.body, error)) {
                return false;
            }
            indexBytes = static_cast<long long>(indexResp.body.size());
            extraFiles = 1;

            try {
                const nlohmann::json indexJson = nlohmann::json::parse(indexResp.body);
                if (indexJson.contains("objects") && indexJson["objects"].is_object()) {
                    for (auto it = indexJson["objects"].begin();
                         it != indexJson["objects"].end(); ++it) {
                        if (!it.value().is_object()) continue;

                        const std::string hash = it.value().value("hash", "");
                        const long long size   = it.value().value("size", 0LL);
                        if (hash.size() < 2) continue;

                        const std::string sub = hash.substr(0, 2);
                        addTask(tasks,
                                std::string(kAssetBase) + sub + "/" + hash,
                                assetsDir + "/objects/" + sub + "/" + hash,
                                hash,
                                size);
                    }
                }
            } catch (const std::exception&) {
                error = "asset 索引无法解析。";
                return false;
            }
        }

        // 5. libraries
        if (version.contains("libraries") && version["libraries"].is_array()) {
            for (const auto& lib : version["libraries"]) {
                if (!lib.is_object() || !rulesAllow(lib)) continue;
                if (!lib.contains("downloads") || !lib["downloads"].is_object()) continue;

                const auto& downloads = lib["downloads"];

                if (downloads.contains("artifact") && downloads["artifact"].is_object()) {
                    const auto& artifact = downloads["artifact"];
                    addTask(tasks,
                            artifact.value("url", ""),
                            librariesDir + "/" + artifact.value("path", ""),
                            artifact.value("sha1", ""),
                            artifact.value("size", 0LL));
                }

                if (lib.contains("natives") && lib["natives"].is_object()
                    && lib["natives"].contains("windows")
                    && downloads.contains("classifiers")
                    && downloads["classifiers"].is_object()) {
                    const std::string key =
                        nativeKey(lib["natives"]["windows"].get<std::string>());

                    if (downloads["classifiers"].contains(key)) {
                        const auto& native = downloads["classifiers"][key];
                        addTask(tasks,
                                native.value("url", ""),
                                librariesDir + "/" + native.value("path", ""),
                                native.value("sha1", ""),
                                native.value("size", 0LL));
                    }
                }
            }
        }

        // 统计总量
        for (const auto& task : tasks) {
            totalBytes += task.size;
        }
        const int filesTotal = extraFiles + static_cast<int>(tasks.size());

        Logger::instance().info(kLogModule,
            "待下载文件: " + std::to_string(filesTotal)
            + "，预计字节: " + std::to_string(totalBytes));

        // 6. 逐个下载
        long long baseBytes = indexBytes;
        for (std::size_t i = 0; i < tasks.size(); ++i) {
            long long fileDone = 0;

            auto onFileProgress = [&](const DownloadProgress& p) {
                fileDone = p.bytesDone;
                if (!progress) return;

                GameDownloadProgress gp;
                gp.filesDone   = extraFiles + static_cast<int>(i);
                gp.filesTotal  = filesTotal;
                gp.bytesDone   = baseBytes + fileDone;
                gp.bytesTotal  = totalBytes + indexBytes;
                gp.currentFile = tasks[i].savePath;
                progress(gp);
            };

            std::string fileError;
            if (!FileDownloader::download(tasks[i], onFileProgress, fileError)) {
                error = "下载失败: " + tasks[i].url + "（" + fileError + "）";
                return false;
            }

            baseBytes += (tasks[i].size > 0) ? tasks[i].size : fileDone;
        }

        if (progress) {
            GameDownloadProgress done;
            done.filesDone   = filesTotal;
            done.filesTotal  = filesTotal;
            done.bytesDone   = totalBytes + indexBytes;
            done.bytesTotal  = totalBytes + indexBytes;
            done.currentFile.clear();
            progress(done);
        }

        Logger::instance().info(kLogModule, "原版核心下载完成: " + instanceName);
        return true;
    }

}