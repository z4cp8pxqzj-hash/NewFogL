#include "process/ProcessMonitor.h"

#include "core/Logger.h"

/**
 * ProcessMonitor.cpp - 进程存活监控实现
 *
 * 文档依据：04 号文档（启动器开发文档）7.2 节
 *
 * 职责：
 *   · 用 OpenProcess(SYNCHRONIZE) 缓存进程句柄
 *   · 用 WaitForSingleObject(h, 0) 零超时判断存活
 *
 * 依赖：
 *   · ProcessMonitor.h
 *   · Logger
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    ProcessMonitor::~ProcessMonitor() {
        stop();
    }

    void ProcessMonitor::start(DWORD pid) {
        std::lock_guard<std::mutex> lock(mutex_);

        // 已经在监控别的进程 → 先释放旧句柄
        if (hProcess_ != nullptr) {
            CloseHandle(hProcess_);
            hProcess_ = nullptr;
        }

        pid_ = pid;

        // SYNCHRONIZE 权限足够等进程退出
        hProcess_ = OpenProcess(SYNCHRONIZE, FALSE, pid);
        if (hProcess_ == nullptr) {
            // 进程可能已退出，或权限不足
            Logger::instance().warn(kLogModule,
                "ProcessMonitor 无法打开 PID " + std::to_string(pid)
                + " (代码 " + std::to_string(GetLastError()) + ")");
            pid_ = 0;
            return;
        }

        Logger::instance().debug(kLogModule,
            "ProcessMonitor 开始监控 PID " + std::to_string(pid));
    }

    void ProcessMonitor::stop() {
        std::lock_guard<std::mutex> lock(mutex_);

        if (hProcess_ != nullptr) {
            CloseHandle(hProcess_);
            hProcess_ = nullptr;
        }
        pid_ = 0;
    }

    bool ProcessMonitor::isRunning() const {
        std::lock_guard<std::mutex> lock(mutex_);

        if (hProcess_ == nullptr) return false;

        // 零超时：立刻返回进程状态
        DWORD ret = WaitForSingleObject(hProcess_, 0);
        return ret == WAIT_TIMEOUT;
    }

    DWORD ProcessMonitor::getPid() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return pid_;
    }

}