#pragma once

#include <string>
#include <functional>

#include "pack/PackManifest.h"

/**
 * PackExporter.h - 整合包导出器
 *
 * 文档依据：04 号文档（启动器开发文档）9.3 节
 *          01 架构文档 5.1 节
 *
 * 职责：
 *   · 收集实例的 mods、configs、存档等文件
 *   · 生成 manifest.json
 *   · 打包为 .nfp (zip) 文件
 *
 * 不负责：
 *   · 与用户交互（由 UI 层负责）
 *   · 修改实例本身的数据
 *
 * 依赖：
 *   · PackManifest - 数据结构
 *   · InstanceConfig - 读取实例配置
 *   · FileUtil - 文件复制
 *   · ProcessLauncher - 调用 tar.exe 进行压缩
 *   · nlohmann-json - 序列化 manifest
 *
 * 被依赖：
 *   · main 流程 / UI 层
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 导出选项
     *
     * 文档依据：04 号文档 9.3 节
     */
    struct ExportOptions {
        std::string packName;
        std::string packVersion;
        std::string author;
        std::string description;
        std::string coverImagePath;     // 可选

        bool includeSaves         = false;
        bool includeResourcepacks = false;
        bool includeShaderpacks   = false;
        bool includeScreenshots   = false;
        bool includeServers       = false;
        bool includeOptions       = false;
        bool includeSkins         = false;
    };

    /**
     * 导出结果
     */
    struct ExportResult {
        bool success = false;
        std::string outputPath;
        unsigned long long fileSize = 0;
        std::string errorMsg;
    };

    class PackExporter {
    public:
        /**
         * 导出实例为 .nfp 整合包
         *
         * 文档依据：04 号文档 9.3 节
         *
         * @param instanceName 要导出的实例名
         * @param outputNfpPath 生成的 .nfp 文件路径
         * @param options 导出选项
         * @param onProgress 进度回调（当前步骤描述），可为空
         * @return 导出结果
         *
         * 注意事项：
         *   · 会在 NewFogL\exports\临时文件\ 下建立临时目录，完成后清理
         *   · 必须包含 mods 目录
         *   · 自动生成 manifest.json
         */
        static ExportResult exportPack(
            const std::string& instanceName,
            const std::string& outputNfpPath,
            const ExportOptions& options,
            std::function<void(const std::string&)> onProgress);
    };

}