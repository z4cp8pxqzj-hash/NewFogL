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

        // 同时要能等退出、能终止；QUERY_LIMITED_INFORMATION 用于读内存信息
        hProcess_ = OpenProcess(
                SYNCHRONIZE | PROCESS_TERMINATE | PROCESS_QUERY_LIMITED_INFORMATION,
                FALSE, pid);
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

    bool ProcessMonitor::terminate(unsigned long exitCode) {
        std::lock_guard<std::mutex> lock(mutex_);

        if (hProcess_ == nullptr) {
            return false;
        }

        // 先零超时确认目标仍活着：已经退出的进程不允许再动，
        // 句柄虽然是同一个对象，但语义上没必要发终止
        if (WaitForSingleObject(hProcess_, 0) != WAIT_TIMEOUT) {
            return true;
        }

        if (!TerminateProcess(hProcess_, static_cast<UINT>(exitCode))) {
            Logger::instance().error(kLogModule,
                "精准终止失败: PID " + std::to_string(pid_)
                + " (代码 " + std::to_string(GetLastError()) + ")");
            return false;
        }

        Logger::instance().warn(kLogModule,
            "已按精确句柄终止进程: PID " + std::to_string(pid_));
        return true;
    }

}