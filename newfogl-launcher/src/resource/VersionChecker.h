#pragma once

#include <string>

/**
 * VersionChecker.h - 内嵌资源版本比对
 *
 * 文档依据：04 号文档（启动器开发文档）11.2 节
 *          08 补充文档 8 部分
 *
 * 职责：
 *   · 定位 %TEMP%\NewFogL\.version 文件
 *   · 读取并解析该文件，比对 resourceVersion
 *   · 决定是否需要重新解压内嵌资源
 *   · 提供写入版本文件的能力
 *
 * 不负责：
 *   · 实际解压内嵌资源（由 ResourceExtractor 负责）
 *   · 清空 %TEMP%\NewFogL\ 目录（由调用方负责）
 *
 * 依赖：
 *   · <windows.h> - GetTempPathA
 *   · nlohmann-json - 解析 .version
 *   · FileUtil - 读写文件
 *   · Constants - RESOURCE_VERSION
 *
 * 被依赖：
 *   · main 流程 - 启动时决定是否解压
 *   · resource/ResourceExtractor - 解压前检查、解压后写入
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · .version 不存在、解析失败、版本不一致 → 均视为"需要解压"
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class VersionChecker {
    public:
        /**
         * 取得 .version 文件的完整路径
         *
         * 文档依据：08 补充文档 8.1 节
         *
         * @return %TEMP%\NewFogL\.version 的绝对路径
         *
         * 注意事项：
         *   · 用 GetTempPathA 获取系统临时目录，不读环境变量
         *   · 不保证目录存在，调用方需自行创建
         */
        static std::string getVersionFilePath();

        /**
         * 判断是否需要重新解压内嵌资源
         *
         * 文档依据：04 号文档 11.2 节、08 补充文档 8 部分
         *
         * @return 需要重新解压返回 true
         *
         * 注意事项：
         *   · 文件不存在 → true
         *   · JSON 解析失败 → true
         *   · resourceVersion 缺失或不等于 RESOURCE_VERSION → true
         *   · 仅当 resourceVersion 完全一致时返回 false
         */
        static bool needsReExtract();

        /**
         * 写入 .version 文件
         *
         * 文档依据：08 补充文档 8.3 节
         *
         * @param exeVersion      当前 exe 版本号
         * @param extractedAt     解压时间（ISO 8601 格式）
         * @param resourceVersion 内嵌资源版本号
         * @return 写入成功返回 true
         *
         * 注意事项：
         *   · 会自动创建 %TEMP%\NewFogL\ 目录
         *   · 写入 UTF-8 无 BOM
         */
        static bool writeVersionFile(const std::string& exeVersion,
                                     const std::string& extractedAt,
                                     const std::string& resourceVersion);
    };

}