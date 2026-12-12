#include "app/Daemon.h"

#include <windows.h>

#include <exception>
#include <vector>

#include "app/LaunchFlow.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/InstanceRunLock.h"

/**
 * Daemon.cpp - 无界面后台启动进程实现
 *
 * 文档依据：04 号文档（启动器开发文档）7.1 节
 *
 * 职责：
 *   · 解析 --daemon 命令行
 *   · 初始化后台日志并执行完整启动流程
 *   · 供界面进程以脱离方式拉起自己
 *
 * 依赖：
 *   · <windows.h> - CreateProcessW / GetModuleFileNameW
 *   · app/LaunchFlow - 启动流程
 *   · core/Logger、core/PathResolver
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Daemon";
        /** 加载器与游戏的输出统一记在这个模块下，便于和守护动作区分 */
        constexpr const char* kGameModule = "Game";
        constexpr const char* kDaemonFlag = "--daemon";
        constexpr const char* kInstancePrefix = "--instance=";

        /**
         * UTF-8 → 宽字符
         *
         * @param str UTF-8 文本
         * @return 宽字符文本；失败返回空串
         */
        std::wstring toWide(const std::string& str) {
            if (str.empty()) return L"";
            const int size = MultiByteToWideChar(
                CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()), nullptr, 0);
            if (size <= 0) return L"";
            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                                result.data(), size);
            return result;
        }
    }

    std::string Daemon::logFilePath() {
        return PathResolver::getLogsDir() + "\\daemon.log";
    }

    bool Daemon::isDaemonMode(int argc, char* argv[]) {
        for (int i = 1; i < argc; ++i) {
            if (argv[i] != nullptr && std::string(argv[i]) == kDaemonFlag) {
                return true;
            }
        }
        return false;
    }

    std::string Daemon::instanceNameFrom(int argc, char* argv[]) {
        for (int i = 1; i < argc; ++i) {
            if (argv[i] == nullptr) continue;
            const std::string arg = argv[i];
            if (arg.rfind(kInstancePrefix, 0) == 0) {
                return arg.substr(std::string(kInstancePrefix).size());
            }
        }
        // 位置参数：--daemon 之后的第一个非选项参数
        for (int i = 1; i < argc; ++i) {
            if (argv[i] == nullptr) continue;
            const std::string arg = argv[i];
            if (arg == kDaemonFlag || arg.rfind("--", 0) == 0) continue;
            return arg;
        }
        return "";
    }

    int Daemon::run(int argc, char* argv[]) {
        const std::string instanceName = instanceNameFrom(argc, argv);
        if (instanceName.empty()) {
            // 没有实例名就不知道要启动什么，属于调用方拼错命令行
            return 6;
        }

        Logger::instance().init(logFilePath(), true);
        Logger::instance().info(kLogModule,
            "后台启动进程就绪，实例: " + instanceName);

        // 实例运行锁：从此刻起直到后台进程结束都持有，
        // 界面进程据此检测"该实例正在运行"并置灰启动按钮，
        // 从根上杜绝第二个实例被重复拉起
        InstanceRunLock runLock(instanceName);

        int code = 0;
        try {
            // 加载器与游戏的每一行都要落盘：后台进程没有界面，
            // 丢掉 stdout 就等于整个启动过程不可观测
            code = LaunchFlow::run(instanceName,
                [](const std::string& line) {
                    Logger::instance().info(kGameModule, line);
                }, nullptr,
                [](const std::string& reportPath) {
                    Logger::instance().warn(kLogModule,
                        "检测到重复版本，需要玩家在启动器里选择保留版本；报告: "
                            + reportPath);
                });
        } catch (const std::exception& e) {
            Logger::instance().error(kLogModule,
                std::string("启动流程异常终止: ") + e.what());
            code = 5;
        } catch (...) {
            Logger::instance().error(kLogModule, "启动流程异常终止: 未知异常");
            code = 5;
        }

        Logger::instance().info(kLogModule,
            "后台启动进程结束，退出码: " + std::to_string(code));
        Logger::instance().close();
        return code;
    }

    std::string Daemon::exePath() {
        std::vector<wchar_t> buffer(MAX_PATH);
        while (true) {
            const DWORD len = GetModuleFileNameW(
                nullptr, buffer.data(), static_cast<DWORD>(buffer.size()));
            if (len == 0) return "";
            if (len < buffer.size() - 1) {
                const int size = WideCharToMultiByte(
                    CP_UTF8, 0, buffer.data(), static_cast<int>(len),
                    nullptr, 0, nullptr, nullptr);
                if (size <= 0) return "";
                std::string result(static_cast<size_t>(size), '\0');
                WideCharToMultiByte(CP_UTF8, 0, buffer.data(), static_cast<int>(len),
                                    result.data(), size, nullptr, nullptr);
                return result;
            }
            // 路径超过缓冲区：翻倍重试，不猜长度
            buffer.resize(buffer.size() * 2);
        }
    }

    bool Daemon::spawnDetached(const std::string& instanceName, std::string& error) {
        const std::string exe = exePath();
        if (exe.empty()) {
            error = "取不到当前程序路径";
            return false;
        }

        std::wstring cmd = L"\"" + toWide(exe) + L"\" ";
        cmd += toWide(kDaemonFlag);
        cmd += L" \"";
        cmd += toWide(instanceName);
        cmd += L"\"";

        STARTUPINFOW startup{};
        startup.cb = sizeof(startup);

        // 一次一组标志尝试：先带 breakaway（UI 被放进 Job 时子进程才能活），
        // 失败再退回不带 breakaway 的组合。这不是猜：breakaway 的失败原因
        // 是确定的（父进程不在 Job 里时返回 ERROR_ACCESS_DENIED）
        const DWORD attempts[] = {
            DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP | CREATE_BREAKAWAY_FROM_JOB,
            DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP
        };

        DWORD lastError = 0;
        for (DWORD flags : attempts) {
            PROCESS_INFORMATION process{};
            std::vector<wchar_t> mutableCmd(cmd.begin(), cmd.end());
            mutableCmd.push_back(L'\0');
            const BOOL ok = CreateProcessW(
                nullptr, mutableCmd.data(), nullptr, nullptr,
                FALSE, flags, nullptr,
                toWide(PathResolver::getNewFogLDir()).c_str(),
                &startup, &process);
            if (ok) {
                // 句柄必须关：否则 UI 进程退出时句柄泄漏，后台进程的退出
                // 通知也永远等不到
                CloseHandle(process.hThread);
                CloseHandle(process.hProcess);
                Logger::instance().info(kLogModule,
                    "已拉起后台启动进程，实例: " + instanceName
                    + "，PID: " + std::to_string(process.dwProcessId));
                return true;
            }
            lastError = GetLastError();
        }

        error = "CreateProcess 失败，错误码 " + std::to_string(lastError);
        return false;
    }

}
