#pragma once

#include <vector>

/**
 * ProcessScanner.h - 系统进程扫描
 *
 * 文档依据：04 号文档（启动器开发文档）7.4 节
 *
 * 职责：
 *   · 扫描系统中所有 java.exe 进程，返回 PID 列表
 *   · 提供"是否存在 java 进程"的快速判断
 *
 * 不负责：
 *   · 终止进程（由 ProcessKiller 负责）
 *   · 判断这些进程属于哪个实例（无法从 PID 推断）
 *
 * 依赖：
 *   · ProcessLauncher - 执行 tasklist
 *   · Logger
 *
 * 被依赖：
 *   · main 流程 - 启动前检查残留 java 进程
 *   · PackExporter - 导出前确认没有游戏在跑
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · PID 用 unsigned long 而不是 DWORD，避免 .h 暴露 <windows.h>
 *   · 基于 tasklist 命令，中文/英文系统均可用（用 /FO CSV 避开表头本地化）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ProcessScanner {
    public:
        /**
         * 查找系统中所有 java.exe 进程
         *
         * 文档依据：04 号文档 7.4 节
         *
         * @return PID 列表；无匹配进程或执行失败时返回空列表
         *
         * 注意事项：
         *   · 只匹配映像名为 java.exe 的进程
         *   · 不区分是加载器 JVM 还是游戏 JVM
         *   · tasklist 执行失败时返回空列表并记 ERROR 日志
         */
        static std::vector<unsigned long> findJavaProcesses();

        /**
         * 判断系统中是否存在 java.exe 进程
         *
         * 文档依据：04 号文档 7.4 节
         *
         * @return 存在返回 true；不存在或扫描失败返回 false
         */
        static bool hasJavaProcess();
    };

}