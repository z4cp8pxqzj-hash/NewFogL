#pragma once

#include <functional>
#include <string>

/**
 * GameDownloader.h - Minecraft 原版核心下载
 *
 * 职责：
 *   · 拉取官方版本清单，定位 1.20.1
 *   · 下载版本 json、客户端 jar、libraries、assets 索引与对象
 *   · 所有文件按官方 SHA-1 校验，已存在且匹配时跳过
 *   · 通过进度回调把文件数与字节数反馈给界面
 *
 * 不负责：
 *   · 登录流程（由 auth/MicrosoftAuth 负责，本模块只检查本地登录态）
 *   · 加载器安装（由 Java 侧 ForgeInstaller 等负责）
 *   · 整合包导入导出
 *
 * 依赖：
 *   · net/HttpClient - 获取版本清单与 asset 索引
 *   · net/FileDownloader - 单文件流式下载与校验
 *   · core/Config / core/PathResolver - 登录态与目录
 *   · nlohmann-json - 解析官方清单
 *
 * 被依赖：
 *   · VersionSelectPage - 新建实例后触发下载
 *
 * 说明：
 *   · 只从 Mojang 官方端点下载，不使用镜像
 *   · 文件按 download.maxThreads 并发下载（默认 64，范围 1~128），
 *     进度回调已做节流与串行化，调用方无需自行加锁
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    /**
     * 整体下载进度
     */
    struct GameDownloadProgress {
        int         filesDone    = 0;   // 已完成文件数
        int         filesTotal   = 0;   // 总文件数
        long long   bytesDone    = 0;   // 已完成字节数
        long long   bytesTotal   = 0;   // 总字节数；0 表示未知
        std::string currentFile;        // 当前文件路径
    };

    class GameDownloader {
    public:
        using Progress = std::function<void(const GameDownloadProgress&)>;

        /**
         * 下载 Minecraft 1.20.1 原版核心到实例目录
         *
         * 文件落点：
         *   · versions/{实例名}/1.20.1.json
         *   · versions/{实例名}/1.20.1.jar
         *   · libraries/...
         *   · assets/indexes/5.json、assets/objects/...
         *
         * @param instanceName 实例名
         * @param progress     进度回调，可为空
         * @param error        失败原因
         * @return 全部成功返回 true
         */
        static bool downloadVanilla(const std::string& instanceName,
                                    const Progress& progress,
                                    std::string& error);
    };

}