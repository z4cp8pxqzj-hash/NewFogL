#pragma once

#include <string>
#include <functional>

/**
 * PackImporter.h - 整合包导入器
 *
 * 文档依据：04 号文档（启动器开发文档）9.4 节
 *          01 架构文档 5.2 节
 *
 * 职责：
 *   · 解压 .nfp 到临时目录
 *   · 读取并校验 manifest.json
 *   · 在 NewFogL 中创建新实例并复制文件
 *   · 同步 Junction
 *
 * 不负责：
 *   · 下载缺失的模组（由外部负责）
 *   · 处理同名冲突的 UI（由 UI 层负责）
 *
 * 依赖：
 *   · PackManifest / ManifestValidator
 *   · InstanceManager / JunctionSync
 *   · FileUtil / ProcessLauncher (调用 tar.exe)
 *
 * 被依赖：
 *   · main 流程 / UI 层
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    struct ImportOptions {
        std::string sourceNfpPath;
        std::string targetInstanceName;
    };

    struct ImportResult {
        bool success = false;
        std::string instanceName;
        std::string errorMsg;
    };

    class PackImporter {
    public:
        /**
         * 导入整合包
         *
         * 文档依据：04 号文档 9.4 节
         *
         * @param options 导入选项
         * @param onProgress 进度回调（当前步骤描述），可为空
         * @return 导入结果
         *
         * 注意事项：
         *   · 如果目标实例已存在，直接返回失败
         *   · 会在 NewFogL\imports\ 下建立临时解压目录
         */
        static ImportResult importPack(
            const ImportOptions& options,
            std::function<void(const std::string&)> onProgress);
    };

}