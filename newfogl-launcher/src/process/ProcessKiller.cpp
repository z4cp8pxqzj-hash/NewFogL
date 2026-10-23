#include "process/ProcessKiller.h"

#include <windows.h>

#include <vector>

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
        // 用 CreateProcessW 直接调用 taskkill。
        // system() 会依赖控制台，GUI 子系统下没有控制台时行为不可靠
        std::wstring cmd = L"taskkill /F /T /PID " + std::to_wstring(pid);
        std::vector<wchar_t> buf(cmd.begin(), cmd.end());
        buf.push_back(L'\0');

        STARTUPINFOW si = {};
        si.cb = sizeof(si);
        si.dwFlags = STARTF_USESHOWWINDOW;
        si.wShowWindow = SW_HIDE;

        PROCESS_INFORMATION pi = {};
        const BOOL started = CreateProcessW(
            nullptr,
            buf.data(),
            nullptr,
            nullptr,
            FALSE,
            CREATE_NO_WINDOW,
            nullptr,
            nullptr,
            &si,
            &pi);

        if (!started) {
            Logger::instance().error(kLogModule,
                "终止进程树失败: 无法启动 taskkill (代码 "
                + std::to_string(GetLastError()) + ")");
            return false;
        }

        WaitForSingleObject(pi.hProcess, 5000);

        DWORD code = 0;
        GetExitCodeProcess(pi.hProcess, &code);
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);

        if (code != 0) {
            Logger::instance().error(kLogModule,
                "终止进程树失败: PID " + std::to_string(pid)
                + " (退出码 " + std::to_string(code) + ")");
            return false;
        }

        Logger::instance().debug(kLogModule,
            "已终止进程树: PID " + std::to_string(pid));
        return true;
    }

}