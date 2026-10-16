#pragma once

#include <string>

/**
 * ProcessKiller.h - 强制终止进程
 *
 * 文档依据：04 号文档（启动器开发文档）7.3 节
 *
 * 职责：
 *   · 强制终止指定 PID 的进程
 *   · 强制终止进程及其所有子进程
 *
 * 不负责：
 *   · 优雅关闭（发 WM_CLOSE 等消息）
 *   · 进程状态监控（由 ProcessMonitor 负责）
 *
 * 依赖：
 *   · <windows.h>（.cpp 内，.h 保持干净）
 *   · Logger
 *
 * 被依赖：
 *   · ProcessMonitor - 超时后强制终止
 *   · main 流程 - 启动前清理残留进程
 *
 * 说明：
 *   · pid 用 unsigned long 而不是 DWORD，避免 .h 暴露 <windows.h>
 *   · DWORD 就是 unsigned long 的别名，语义等价
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ProcessKiller {
    public:
        /**
         * 强制终止指定进程
         *
         * 文档依据：04 号文档 7.3 节
         *
         * @param pid 进程 ID
         * @return 成功返回 true；失败返回 false 并记 ERROR 日志
         *
         * 注意事项：
         *   · 不能杀 System / 受保护进程
         *   · 只杀指定 PID，不涉及它的子进程
         */
        static bool killProcess(unsigned long pid);

        /**
         * 强制终止进程及其所有子进程
         *
         * 文档依据：04 号文档 7.3 节
         *
         * @param pid 根进程 ID
         * @return 成功返回 true；失败返回 false
         *
         * 注意事项：
         *   · 通过 taskkill /F /T 实现
         *   · 会递归终止所有子孙进程
         */
        static bool killProcessTree(unsigned long pid);
    };

}