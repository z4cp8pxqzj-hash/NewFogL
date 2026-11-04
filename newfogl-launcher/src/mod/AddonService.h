#pragma once

#include "mod/AddonTypes.h"
#include "net/FileDownloader.h"

#include <functional>
#include <string>

/**
 * AddonService.h - Mod 下载统一门面
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · UI 只与本类打交道，不直接调用具体平台客户端
 *   · 把下载结果落到当前实例的 mods 目录，并做 SHA-1 校验
 *   · 以后接别的来源时只在这里分流，UI 不用改
 *
 * 不负责：
 *   · 搜索与版本查询的实现（由 ModrinthClient 负责）
 *   · 线程调度（调用方决定在哪个线程执行，本类全是同步方法）
 *
 * 依赖：
 *   · ModrinthClient
 *   · net/FileDownloader
 *
 * 被依赖：
 *   · ui/ModBrowserDialog
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {
namespace AddonService {

    /**
     * 搜索项目
     *
     * @param query 查询条件
     * @param out   结果集
     * @return 成功返回 true
     */
    bool search(const Addons::Query& query, Addons::Results& out);

    /**
     * 查询项目版本
     *
     * @param projectId   项目 id
     * @param gameVersion 游戏版本
     * @param loader      加载器
     * @param out         版本列表
     * @return 成功返回 true
     */
    bool fetchVersions(const std::string& projectId,
                       const std::string& gameVersion,
                       const std::string& loader,
                       Addons::Versions& out);

    /**
     * 下载一个版本文件到 mods 目录
     *
     * 同名文件已存在且 SHA-1 一致时直接跳过；不一致时覆盖。
     *
     * @param file     版本文件
     * @param modsDir  当前实例的 mods 目录
     * @param progress 下载进度回调，可为空
     * @param savePath 实际保存路径（输出）
     * @param error    失败原因（输出）
     * @return 成功返回 true
     */
    bool download(const Addons::File& file,
                  const std::string& modsDir,
                  const std::function<void(const DownloadProgress&)>& progress,
                  std::string& savePath,
                  std::string& error);

}
}
