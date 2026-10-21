#pragma once

#include <string>

/**
 * Sha1.h - SHA-1 校验
 *
 * 职责：
 *   · 计算文件或内存数据的 SHA-1，用于官方下载校验
 *
 * 不负责：
 *   · 下载本身（由 net/FileDownloader 负责）
 *
 * 依赖：
 *   · Windows CryptAPI（advapi32）
 *
 * 被依赖：
 *   · net/FileDownloader - 下载完成后的完整性校验
 *   · resource/GameDownloader - 文件跳过判断
 *
 * 说明：
 *   · Minecraft 官方清单使用 SHA-1，这里只实现该算法
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    class Sha1 {
    public:
        /**
         * 计算文件 SHA-1
         *
         * @param path 文件路径
         * @return 40 位小写十六进制；文件打不开返回空串
         */
        static std::string ofFile(const std::string& path);

        /**
         * 计算内存数据的 SHA-1
         *
         * @param data 数据指针
         * @param size 字节数
         * @return 40 位小写十六进制；失败返回空串
         */
        static std::string ofBytes(const void* data, std::size_t size);
    };

}