#pragma once

#include <windows.h>

#include <mutex>

/**
 * ProcessMonitor.h - 进程存活监控
 *
 * 文档依据：04 号文档（启动器开发文档）7.2 节
 *
 * 职责：
 *   · 缓存进程句柄，提供"是否还在运行"的快速判断
 *   · 提供 PID 供 ProcessKiller 使用
 *   · 对缓存的句柄执行 TerminateProcess，确保只作用于目标进程
 *
 * 不负责：
 *   · 拉起进程（由 ProcessLauncher 负责）
 *   · 按映像名扫描或批量终止（由 ProcessKiller 负责）
 *   · 解析 stdout（由 ipc/StdoutReader 负责）
 *
 * 依赖：
 *   · <windows.h> - OpenProcess / WaitForSingleObject
 *   · <mutex>
 *
 * 被依赖：
 *   · ProcessLauncher - 拉起后交给 Monitor 跟踪
 *   · main 流程 - 判断残留进程是否需清理
 *
 * 说明：
 *   · 本类非单例，调用方按需创建
 *   · 生命周期结束时必须调用 stop()（或在析构时自动关闭句柄）
 *   · 与 04 号文档 7.2 节的偏差：增加缓存的 hProcess_，用 mutex 替代 atomic
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ProcessMonitor {
    public:
        ProcessMonitor() = default;
        ~ProcessMonitor();

        // 禁止拷贝（持有句柄，拷贝会导致重复关闭）
        ProcessMonitor(const ProcessMonitor&) = delete;
        ProcessMonitor& operator=(const ProcessMonitor&) = delete;

        /**
         * 开始监控指定进程
         *
         * 文档依据：04 号文档 7.2 节
         *
         * @param pid 目标进程 ID
         *
         * 注意事项：
         *   · 若已经在监控别的进程，会先停止旧监控
         *   · 若目标进程不存在，OpenProcess 失败，isRunning 立即返回 false
         */
        void start(DWORD pid);

        /**
         * 停止监控并释放句柄
         *
         * 文档依据：04 号文档 7.2 节
         *
         * 注意事项：
         *   · 只释放句柄，不杀进程
         *   · 调用后 isRunning 恒为 false，getPid 恒为 0
         */
        void stop();

        /**
         * 查询进程是否还在运行
         *
         * 文档依据：04 号文档 7.2 节
         *
         * @return 仍在运行返回 true；已退出或未开始监控返回 false
         */
        bool isRunning() const;

        /**
         * 取得当前监控的 PID
         *
         * 文档依据：04 号文档 7.2 节
         *
         * @return PID；未开始监控时返回 0
         */
        DWORD getPid() const;

        /**
         * 终止当前监控的进程
         *
         * 文档依据：04 号文档 7.3 节（精准击杀）
         *
         * @param exitCode 终止码
         * @return 成功返回 true；未监控或调用失败返回 false
         *
         * 注意事项：
         *   · 只对 start() 打开的句柄调用 TerminateProcess，不按 PID 重新打开，
         *     避免进程已退出后 PID 被复用造成误杀
         *   · 调用方应先给足宽限期，本方法不负责优雅停机
         */
        bool terminate(unsigned long exitCode = 1);

    private:
        mutable std::mutex mutex_;
        DWORD  pid_      = 0;
        HANDLE hProcess_ = nullptr;
    };

}