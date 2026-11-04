#include "mod/ModrinthClient.h"

#include "net/HttpClient.h"

#include <nlohmann/json.hpp>

#include <cctype>
#include <cstdio>
#include <exception>
#include <string>

/**
 * ModrinthClient.cpp - Modrinth v2 API 实现
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 拼 API 地址与查询参数（搜索词、游戏版本、加载器）
 *   · 解析 JSON 为 Addons 结构
 *
 * 依赖：
 *   · net/HttpClient - 同步 GET
 *   · nlohmann/json  - JSON 解析
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {
namespace ModrinthClient {

    namespace {

        constexpr const char* kApi = "https://api.modrinth.com/v2";
        constexpr const char* kWeb = "https://modrinth.com/mod/";

        using json = nlohmann::json;

        /**
         * URL 百分号编码
         *
         * @param text 原始文本
         * @return 编码后的文本
         */
        std::string encode(const std::string& text) {
            std::string out;
            out.reserve(text.size() * 3);
            for (char c : text) {
                const unsigned char uc = static_cast<unsigned char>(c);
                if (std::isalnum(uc) || c == '-' || c == '_' || c == '.' || c == '~') {
                    out += c;
                } else {
                    char buf[4];
                    std::snprintf(buf, sizeof(buf), "%%%02X", uc);
                    out += buf;
                }
            }
            return out;
        }

        /**
         * 从 JSON 节点安全取字符串
         *
         * @param node JSON 对象
         * @param key  字段名
         * @return 字段值；缺失或类型不符返回空串
         */
        std::string text(const json& node, const char* key) {
            auto it = node.find(key);
            return (it != node.end() && it->is_string()) ? it->get<std::string>() : std::string();
        }

        /**
         * 从 JSON 节点安全取整数
         *
         * @param node JSON 对象
         * @param key  字段名
         * @return 字段值；缺失返回 0
         */
        long long number(const json& node, const char* key) {
            auto it = node.find(key);
            return (it != node.end() && it->is_number()) ? it->get<long long>() : 0;
        }

        /**
         * 从 JSON 节点取字符串数组
         *
         * @param node JSON 对象
         * @param key  字段名
         * @return 字符串列表；缺失返回空列表
         */
        std::vector<std::string> strings(const json& node, const char* key) {
            std::vector<std::string> out;
            auto it = node.find(key);
            if (it == node.end() || !it->is_array()) {
                return out;
            }
            for (const json& item : *it) {
                if (item.is_string()) {
                    out.push_back(item.get<std::string>());
                }
            }
            return out;
        }

    }

    bool search(const Addons::Query& query, Addons::Results& out) {
        out.status = Addons::Status::Loading;
        out.hits.clear();
        out.error.clear();

        // 平台类型固定为 mod；游戏版本与加载器都走 facets 过滤
        std::string facets = "[[\"project_type:mod\"]";
        if (!query.gameVersion.empty()) {
            facets += ",[\"versions:" + query.gameVersion + "\"]";
        }
        if (!query.loader.empty()) {
            facets += ",[\"categories:" + query.loader + "\"]";
        }
        facets += "]";

        const int limit = query.pageSize > 0 ? query.pageSize : 20;
        const int offset = query.page > 0 ? query.page * limit : 0;

        std::string url = std::string(kApi) + "/search"
                + "?limit=" + std::to_string(limit)
                + "&offset=" + std::to_string(offset)
                + "&index=relevance"
                + "&facets=" + encode(facets);
        if (!query.text.empty()) {
            url += "&query=" + encode(query.text);
        }

        HttpResponse resp = HttpClient::get(url);
        if (!resp.ok()) {
            out.status = Addons::Status::Failed;
            out.error = resp.error.empty()
                    ? "Modrinth 返回 HTTP " + std::to_string(resp.statusCode)
                    : resp.error;
            return false;
        }

        try {
            const json root = json::parse(resp.body);
            out.total = static_cast<int>(number(root, "total_hits"));

            auto hits = root.find("hits");
            if (hits != root.end() && hits->is_array()) {
                for (const json& item : *hits) {
                    Addons::Hit hit;
                    hit.id = text(item, "project_id");
                    if (hit.id.empty()) {
                        hit.id = text(item, "slug");
                    }
                    hit.slug = text(item, "slug");
                    hit.title = text(item, "title");
                    hit.description = text(item, "description");
                    hit.author = text(item, "author");
                    hit.iconUrl = text(item, "icon_url");
                    hit.pageUrl = hit.slug.empty() ? std::string() : std::string(kWeb) + hit.slug;
                    hit.categories = strings(item, "categories");
                    hit.downloads = number(item, "downloads");
                    hit.follows = number(item, "follows");
                    out.hits.push_back(std::move(hit));
                }
            }
        } catch (const std::exception& e) {
            out.status = Addons::Status::Failed;
            out.error = std::string("Modrinth 返回的 JSON 无法解析: ") + e.what();
            return false;
        }

        out.status = Addons::Status::Ready;
        return true;
    }

    bool fetchVersions(const std::string& projectId,
                       const std::string& gameVersion,
                       const std::string& loader,
                       Addons::Versions& out) {
        out.status = Addons::Status::Loading;
        out.list.clear();
        out.error.clear();

        if (projectId.empty()) {
            out.status = Addons::Status::Failed;
            out.error = "项目 id 为空";
            return false;
        }

        std::string url = std::string(kApi) + "/project/" + encode(projectId) + "/version";
        std::string separator = "?";

        if (!gameVersion.empty()) {
            url += separator + "game_versions=" + encode("[\"" + gameVersion + "\"]");
            separator = "&";
        }
        if (!loader.empty()) {
            url += separator + "loaders=" + encode("[\"" + loader + "\"]");
        }

        HttpResponse resp = HttpClient::get(url);
        if (!resp.ok()) {
            out.status = Addons::Status::Failed;
            out.error = resp.error.empty()
                    ? "Modrinth 返回 HTTP " + std::to_string(resp.statusCode)
                    : resp.error;
            return false;
        }

        try {
            const json root = json::parse(resp.body);
            if (!root.is_array()) {
                out.status = Addons::Status::Failed;
                out.error = "Modrinth 返回的版本列表格式不正确";
                return false;
            }

            for (const json& item : root) {
                Addons::Version version;
                version.id = text(item, "id");
                version.projectId = text(item, "project_id");
                version.name = text(item, "name");
                version.number = text(item, "version_number");
                version.type = text(item, "version_type");
                version.published = text(item, "date_published");
                version.gameVersions = strings(item, "game_versions");
                version.loaders = strings(item, "loaders");
                version.downloads = number(item, "downloads");

                auto files = item.find("files");
                if (files != item.end() && files->is_array()) {
                    for (const json& fileNode : *files) {
                        Addons::File file;
                        file.url = text(fileNode, "url");
                        file.filename = text(fileNode, "filename");
                        file.size = number(fileNode, "size");

                        auto hashes = fileNode.find("hashes");
                        if (hashes != fileNode.end() && hashes->is_object()) {
                            file.sha1 = text(*hashes, "sha1");
                        }

                        auto primary = fileNode.find("primary");
                        if (primary != fileNode.end() && primary->is_boolean()) {
                            file.primary = primary->get<bool>();
                        }

                        if (!file.url.empty()) {
                            version.files.push_back(std::move(file));
                        }
                    }
                }

                if (!version.id.empty()) {
                    out.list.push_back(std::move(version));
                }
            }
        } catch (const std::exception& e) {
            out.status = Addons::Status::Failed;
            out.error = std::string("Modrinth 返回的 JSON 无法解析: ") + e.what();
            return false;
        }

        out.status = Addons::Status::Ready;
        return true;
    }

}
}
