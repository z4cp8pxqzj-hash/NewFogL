#pragma once

#include <string>

/**
 * FileLock.h - 文件占用检测
 *
 * 文档依据：04 号文档（启动器开发文档）6.4 节
 *
 * 职责：
 *   · 检测单个文件是否被其他进程占用
 *   · 检测目录下是否存在被占用的文件
 *
 * 不负责：
 *   · 强制解除占用（由 ProcessKiller 负责）
 *   · 判断应该等待还是放弃（由调用方负责）
 *
 * 依赖：
 *   · <windows.h> - CreateFileA / GetLastError
 *   · FileUtil - 遍历目录
 *   · Logger - 错误日志
 *
 * 被依赖：
 *   · ModDeployer - 部署前检查目标文件
 *   · PackExporter - 导出前检查部署区
 *   · PackImporter - 导入前检查目标实例
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 检测原理：以独占方式（dwShareMode = 0）尝试打开文件
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class FileLock {
    public:
        /**
         * 检测单个文件是否被占用
         *
         * 文档依据：04 号文档 6.4 节
         *
         * @param path 文件路径
         * @return 被占用或无法访问返回 true；文件可正常打开返回 false
         *
         * 注意事项：
         *   · 文件不存在时也返回 true（保守策略：视为"不可用"）
         *   · 原理：独占模式打开，成功则说明没有其他进程占用
         */
        static bool isFileLocked(const std::string& path);

        /**
         * 检测目录下是否存在被占用的文件
         *
         * 文档依据：04 号文档 6.4 节
         *
         * @param dir 目录路径
         * @return 任意一个直接子文件被占用返回 true；全都没被占用返回 false
         *
         * 注意事项：
         *   · 只检测直接子文件，不递归子目录
         *   · 目录不存在或读取失败视为"未锁定"（交给调用方另行处理）
         */
        static bool isDirectoryLocked(const std::string& dir);
    };

}