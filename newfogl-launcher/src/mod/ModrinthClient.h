#pragma once

#include "mod/AddonTypes.h"

#include <string>

/**
 * ModrinthClient.h - Modrinth 接口客户端
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 调用 Modrinth v2 API 做项目搜索与版本查询
 *   · 把 JSON 转成 Addons 的公共结构
 *
 * 不负责：
 *   · 下载文件（由 AddonService + net/FileDownloader 负责）
 *   · 线程调度（调用方决定在哪个线程执行，本类全是同步方法）
 *
 * 依赖：
 *   · net/HttpClient
 *   · nlohmann/json
 *
 * 被依赖：
 *   · AddonService - 统一门面
 *
 * 说明：
 *   · Modrinth 要求请求带 User-Agent 标识应用，否则可能被限流
 *   · API 无需密钥
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {
namespace ModrinthClient {

    /**
     * 搜索项目
     *
     * @param query 查询条件
     * @param out   结果集（输出）
     * @return 成功返回 true；失败时 out.error 有原因
     */
    bool search(const Addons::Query& query, Addons::Results& out);

    /**
     * 查询项目的版本列表
     *
     * @param projectId   项目 id 或 slug
     * @param gameVersion 游戏版本，空表示不过滤
     * @param loader      加载器，空表示不过滤
     * @param out         版本列表（输出）
     * @return 成功返回 true；失败时 out.error 有原因
     */
    bool fetchVersions(const std::string& projectId,
                       const std::string& gameVersion,
                       const std::string& loader,
                       Addons::Versions& out);

}
}
