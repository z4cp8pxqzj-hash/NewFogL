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

        /**
         * 杀后复核：目标 PID 是否仍存活（M09-004）
         *
         * 仅凭 TerminateProcess / taskkill 的返回值判定不可靠——
         * 进程可能处于退出路径（句柄还在但已 Terminate），也可能被
         * reparent 出 /T 子树而漏杀。这里用只读探测确认：
         *   · 打不开句柄        → PID 已不存在，确认死亡
         * · 打得开且仍在活跃态 → 疑似残留或 PID 复用，报失败让
         *                          调用方回退按精确句柄终止
         * · 打得开但已在退出中  → 视作成功
         *
         * @param pid 目标 PID
         * @return 目标确认死亡返回 true
         */
        bool confirmTerminated(unsigned long pid) {
            HANDLE probe = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION,
                                       FALSE, pid);
            if (probe == nullptr) {
                return true;
            }
            DWORD exitCode = 0;
            GetExitCodeProcess(probe, &exitCode);
            CloseHandle(probe);
            return exitCode != STILL_ACTIVE;
        }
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

        // M09-004：杀后复核，TerminateProcess 异步、返回 true 不等于
        // 已死透；仍活跃则报失败，调用方回退按精确句柄终止
        if (!confirmTerminated(pid)) {
            Logger::instance().error(kLogModule,
                "终止进程后 PID 仍活跃，疑似未死透或 PID 复用: "
                + std::to_string(pid));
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

        // M09-004 修复：taskkill 退出码为 0 也不代表根 PID 死透——
        // 被重父化的进程不在 /T 子树内，PID 复用也可能让"杀对 PID"
        // 变成"杀了别人"。杀后复核，仍活跃就报失败，让调用方回退到
        // 按精确句柄终止（LaunchFlow 已有该回退）
        if (!confirmTerminated(pid)) {
            Logger::instance().error(kLogModule,
                "终止进程树后目标 PID 仍活跃（reparent 残留或 PID 复用）: "
                + std::to_string(pid));
            return false;
        }

        Logger::instance().debug(kLogModule,
            "已终止进程树: PID " + std::to_string(pid));
        return true;
    }

}