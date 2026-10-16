#pragma once

#include <string>

/**
 * HardLink.h - NTFS 硬链接操作
 *
 * 文档依据：04 号文档（启动器开发文档）6.2 节
 *
 * 职责：
 *   · 创建文件硬链接
 *
 * 不负责：
 *   · 判断是否应该创建硬链接（由 ModDeployer / FileLinker 负责）
 *   · 硬链接失败后的降级逻辑（由 FileLinker 负责）
 *   · 目录链接 / Junction（由 Junction 负责）
 *
 * 依赖：
 *   · <windows.h> - CreateHardLinkA
 *   · Logger - 失败时记录错误码
 *
 * 被依赖：
 *   · FileLinker - 部署模组时调用
 *   · ModDeployer - 部署流程中调用
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 硬链接只在 NTFS 上有效，且源和链接必须同盘
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class HardLink {
    public:
        /**
         * 创建文件硬链接
         *
         * 文档依据：04 号文档 6.2 节
         *
         * @param source 已存在的源文件路径
         * @param target 要创建的链接路径（新名字）
         * @return 成功返回 true；失败返回 false 并写 ERROR 日志
         *
         * 注意事项：
         *   · 硬链接 = 两个文件名指向同一份数据，不占额外磁盘空间
         *   · 只在 NTFS 文件系统上有效
         *   · source 和 target 必须位于同一个磁盘分区
         *   · target 必须不存在（不会覆盖已有文件）
         *   · 失败原因写入 GetLastError()，日志中会翻译成可读文本
         */
        static bool createHardLink(const std::string& source,
                                   const std::string& target);
    };

}