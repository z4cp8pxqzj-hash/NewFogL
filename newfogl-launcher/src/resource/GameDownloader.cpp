#include "resource/GameDownloader.h"

#include <atomic>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <thread>
#include <unordered_set>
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

        // 去重：不同库可能声明同一个 artifact 路径，并发写会产生 .part 冲突
        {
            std::vector<DownloadTask> unique;
            unique.reserve(tasks.size());
            std::unordered_set<std::string> seen;
            for (const auto& task : tasks) {
                if (seen.insert(task.savePath).second) {
                    unique.push_back(task);
                }
            }
            tasks.swap(unique);
        }

        // 统计总量
        for (const auto& task : tasks) {
            totalBytes += task.size;
        }
        const int filesTotal = extraFiles + static_cast<int>(tasks.size());

        // 并发线程数：取配置值，限制在 1~128，且不超过任务数
        int threadCount = cfg.download.maxThreads;
        if (threadCount < 1) threadCount = 1;
        if (threadCount > 128) threadCount = 128;
        if (static_cast<std::size_t>(threadCount) > tasks.size()) {
            threadCount = static_cast<int>(tasks.size());
        }

        Logger::instance().info(kLogModule,
            "待下载文件: " + std::to_string(filesTotal)
            + "，预计字节: " + std::to_string(totalBytes)
            + "，并发线程: " + std::to_string(threadCount));

        if (tasks.empty()) {
            if (progress) {
                GameDownloadProgress done;
                done.filesDone   = filesTotal;
                done.filesTotal  = filesTotal;
                done.bytesDone   = indexBytes;
                done.bytesTotal  = indexBytes;
                progress(done);
            }
            Logger::instance().info(kLogModule, "原版核心下载完成: " + instanceName);
            return true;
        }

        // 6. 并发下载：任务队列 + 原子计数 + 首个错误即中止
        std::atomic<std::size_t> nextIndex{0};
        std::atomic<long long>   bytesDone{indexBytes};
        std::atomic<int>         filesDone{extraFiles};
        std::atomic<bool>        aborted{false};

        std::mutex errorMutex;
        std::string firstError;

        // 进度回调加锁串行化，并按 100ms 节流，避免几千个资源把 UI 刷爆
        std::mutex progressMutex;
        auto lastReport = std::chrono::steady_clock::now()
                        - std::chrono::seconds(1);

        auto reportProgress = [&](const std::string& currentFile, bool force) {
            if (!progress) return;

            std::lock_guard<std::mutex> lock(progressMutex);
            const auto now = std::chrono::steady_clock::now();
            if (!force
                && now - lastReport < std::chrono::milliseconds(100)) {
                return;
            }
            lastReport = now;

            GameDownloadProgress gp;
            gp.filesDone   = filesDone.load();
            gp.filesTotal  = filesTotal;
            gp.bytesDone   = bytesDone.load();
            gp.bytesTotal  = totalBytes + indexBytes;
            gp.currentFile = currentFile;
            progress(gp);
        };

        auto worker = [&]() {
            while (!aborted.load(std::memory_order_relaxed)) {
                const std::size_t i = nextIndex.fetch_add(1);
                if (i >= tasks.size()) break;

                long long reported = 0;
                auto onFileProgress = [&](const DownloadProgress& p) {
                    const long long delta = p.bytesDone - reported;
                    if (delta > 0) {
                        reported = p.bytesDone;
                        bytesDone.fetch_add(delta, std::memory_order_relaxed);
                    }
                    reportProgress(tasks[i].savePath, false);
                };

                std::string fileError;
                if (!FileDownloader::download(tasks[i], onFileProgress, fileError)) {
                    {
                        std::lock_guard<std::mutex> lock(errorMutex);
                        if (firstError.empty()) {
                            firstError = "下载失败: " + tasks[i].url
                                       + "（" + fileError + "）";
                        }
                    }
                    aborted.store(true);
                    break;
                }

                // 已存在被跳过的文件可能只回调一次，这里补齐未上报的字节数
                const long long expected = tasks[i].size;
                if (expected > reported) {
                    bytesDone.fetch_add(expected - reported, std::memory_order_relaxed);
                }

                filesDone.fetch_add(1);
                reportProgress(tasks[i].savePath, true);
            }
        };

        std::vector<std::thread> workers;
        workers.reserve(static_cast<std::size_t>(threadCount));
        for (int i = 0; i < threadCount; ++i) {
            workers.emplace_back(worker);
        }
        for (auto& t : workers) {
            t.join();
        }

        if (!firstError.empty()) {
            error = firstError;
            return false;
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