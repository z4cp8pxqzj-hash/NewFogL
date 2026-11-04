#pragma once

#include <string>
#include <vector>

/**
 * AddonTypes.h - Mod 下载的数据结构
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 定义搜索查询、搜索结果、项目版本、版本文件的公共结构
 *   · 让 UI 只依赖这一套结构，不直接接触具体平台的 JSON
 *
 * 不负责：
 *   · 网络请求与 JSON 解析（由 ModrinthClient 负责）
 *   · 下载落盘（由 AddonService 负责）
 *
 * 说明：
 *   · 结构形状参考 b-launcher（作者 cubk，MIT 协议）的 Addons 模块，
 *     按 NewFogL 的 Qt 风格重写，未直接复制其源码
 *   · 当前只对接 Modrinth
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {
namespace Addons {

    /**
     * 加载状态
     */
    enum class Status {
        Loading,
        Ready,
        Failed
    };

    /**
     * 搜索查询
     */
    struct Query {
        std::string text;              // 搜索词，空表示按热门排序
        std::string gameVersion;       // 例如 1.20.1
        std::string loader;            // fabric / forge / neoforge，空表示不过滤
        int page = 0;                  // 从 0 开始
        int pageSize = 20;
    };

    /**
     * 一条搜索结果
     */
    struct Hit {
        std::string id;                // 项目 id
        std::string slug;              // 项目 slug
        std::string title;
        std::string description;
        std::string author;
        std::string iconUrl;
        std::string pageUrl;
        std::vector<std::string> categories;
        long long downloads = 0;
        long long follows = 0;
    };

    /**
     * 版本里的一个文件
     */
    struct File {
        std::string url;
        std::string filename;
        std::string sha1;              // 期望 SHA-1，空表示不校验
        long long size = 0;
        bool primary = false;
    };

    /**
     * 一个项目版本
     */
    struct Version {
        std::string id;
        std::string projectId;
        std::string name;              // 显示名
        std::string number;            // 版本号，例如 1.2.3
        std::string type;              // release / beta / alpha
        std::string published;         // 发布时间，ISO 8601
        std::vector<std::string> gameVersions;
        std::vector<std::string> loaders;
        long long downloads = 0;
        std::vector<File> files;

        /**
         * 取主文件；没有标 primary 时退回第一个
         *
         * @return 文件指针；列表为空返回 nullptr
         */
        const File* primaryFile() const;
    };

    /**
     * 搜索结果集
     */
    struct Results {
        Status status = Status::Ready;
        std::vector<Hit> hits;
        int total = 0;
        std::string error;
    };

    /**
     * 版本列表结果集
     */
    struct Versions {
        Status status = Status::Ready;
        std::vector<Version> list;
        std::string error;
    };

}
}
