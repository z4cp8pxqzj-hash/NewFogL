#include "process/ProcessKiller.h"

#include <windows.h>

#include "core/Logger.h"

/**
 * ProcessKiller.cpp - 强制终止进程实现
 *
 * 文档依据：04 号文档（启动器开发文档）7.3 节
 *
 * 职责：
 *   · 用 OpenProcess + TerminateProcess 杀单个进程
 *   · 用 taskkill /F /T 杀进程树
 *
 * 依赖：
 *   · ProcessKiller.h
 *   · Logger
 *   · <windows.h>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    bool ProcessKiller::killProcess(unsigned long pid) {
        HANDLE h = OpenProcess(PROCESS_TERMINATE, FALSE, pid);
        if (h == nullptr) {
            Logger::instance().error(kLogModule,
                "终止进程失败: 无法打开 PID " + std::to_string(pid)
                + " (代码 " + std::to_string(GetLastError()) + ")");
            return false;
        }

        BOOL ok = TerminateProcess(h, 1);
        CloseHandle(h);

        if (!ok) {
            Logger::instance().error(kLogModule,
                "终止进程失败: PID " + std::to_string(pid)
                + " (代码 " + std::to_string(GetLastError()) + ")");
            return false;
        }

        Logger::instance().debug(kLogModule,
            "已终止进程: PID " + std::to_string(pid));
        return true;
    }

    bool ProcessKiller::killProcessTree(unsigned long pid) {
        std::string cmd = "taskkill /F /T /PID "
                        + std::to_string(pid) + " >nul 2>&1";

        int result = system(cmd.c_str());
        if (result != 0) {
            Logger::instance().error(kLogModule,
                "终止进程树失败: PID " + std::to_string(pid)
                + " (退出码 " + std::to_string(result) + ")");
            return false;
        }

        Logger::instance().debug(kLogModule,
            "已终止进程树: PID " + std::to_string(pid));
        return true;
    }

}