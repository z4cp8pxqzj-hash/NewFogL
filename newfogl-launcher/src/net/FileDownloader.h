#pragma once

#include <functional>
#include <string>

/**
 * FileDownloader.h - 单文件流式下载
 *
 * 职责：
 *   · 通过 WinHTTP 把 URL 下载到指定路径
 *   · 写入 .part 临时文件，成功后改名，避免半成品占位
 *   · 下载完成后按预期 SHA-1 校验
 *   · 已存在且校验通过时直接跳过
 *
 * 不负责：
 *   · 多文件编排（由 resource/GameDownloader 负责）
 *   · 进度界面（由调用方把回调接到 UI）
 *
 * 依赖：
 *   · Windows WinHTTP
 *   · core/Sha1
 *
 * 被依赖：
 *   · resource/GameDownloader
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    /**
     * 单个下载任务
     */
    struct DownloadTask {
        std::string url;       // 下载地址
        std::string savePath;  // 保存路径
        long long   size = 0;  // 预期字节数；0 表示未知
        std::string sha1;      // 预期 SHA-1；空表示不校验
    };

    /**
     * 当前文件的下载进度
     */
    struct DownloadProgress {
        long long bytesDone  = 0;  // 已下载字节
        long long bytesTotal = 0;  // 总字节；0 表示未知
    };

    class FileDownloader {
    public:
        using Progress = std::function<void(const DownloadProgress&)>;

        /**
         * 下载单个文件
         *
         * @param task     下载任务
         * @param progress 进度回调，可为空
         * @param error    失败原因
         * @return 成功返回 true
         */
        static bool download(const DownloadTask& task,
                             const Progress& progress,
                             std::string& error);

        /**
         * 校验文件 SHA-1
         *
         * @param task 下载任务（使用 savePath 与 sha1）
         * @return 匹配返回 true；sha1 为空时返回 true
         */
        static bool verifySha1(const DownloadTask& task);
    };

}