#include "process/ProcessLauncher.h"

#include <windows.h>

#include <thread>
#include <vector>

#include "core/Logger.h"

/**
 * ProcessLauncher.cpp - 子进程拉起与 stdout 捕获实现
 *
 * 文档依据：04 号文档（启动器开发文档）7.1 节
 *
 * 职责：
 *   · CreatePipe 创建匿名管道
 *   · CreateProcessA 拉起子进程，stdout/stderr 重定向到管道
 *   · 子线程读管道，按行拆分，回调转发
 *   · WaitForSingleObject 等退出，GetExitCodeProcess 取退出码
 *
 * 依赖：
 *   · ProcessLauncher.h
 *   · Logger
 *   · <windows.h> / <thread> / <vector>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    ProcessResult ProcessLauncher::executeAndWait(
        const std::string& cmdLine,
        const std::string& workingDir,
        std::function<void(const std::string&)> onOutput) {

        ProcessResult result;

        // ---- 1. 创建匿名管道 ----
        SECURITY_ATTRIBUTES sa = {};
        sa.nLength = sizeof(sa);
        sa.bInheritHandle = TRUE;   // 让子进程能继承写端
        sa.lpSecurityDescriptor = nullptr;

        HANDLE hReadPipe  = nullptr;
        HANDLE hWritePipe = nullptr;
        if (!CreatePipe(&hReadPipe, &hWritePipe, &sa, 0)) {
            result.exitCode = 0xFFFFFFFF;
            result.errorMsg = "CreatePipe 失败 (代码 "
                            + std::to_string(GetLastError()) + ")";
            Logger::instance().error(kLogModule, result.errorMsg);
            return result;
        }

        // 读端不让子进程继承；否则父进程关了写端，子进程还拿着读端，
        // ReadFile 永远等不到 EOF
        SetHandleInformation(hReadPipe, HANDLE_FLAG_INHERIT, 0);

        // ---- 2. 准备 STARTUPINFO ----
        STARTUPINFOA si = {};
        si.cb          = sizeof(si);
        si.dwFlags     = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
        si.wShowWindow = SW_HIDE;
        si.hStdInput   = nullptr;
        si.hStdOutput  = hWritePipe;
        si.hStdError   = hWritePipe;   // stderr 合并到 stdout

        // ---- 3. CreateProcessA 需要可写的命令行缓冲区 ----
        std::vector<char> cmdBuf(cmdLine.begin(), cmdLine.end());
        cmdBuf.push_back('\0');

        const char* workDir = workingDir.empty() ? nullptr : workingDir.c_str();

        PROCESS_INFORMATION pi = {};
        BOOL ok = CreateProcessA(
            nullptr,                // lpApplicationName：从命令行推断
            cmdBuf.data(),          // lpCommandLine：可写拷贝
            nullptr,                // lpProcessAttributes
            nullptr,                // lpThreadAttributes
            TRUE,                   // bInheritHandles
            CREATE_NO_WINDOW,       // 不显示控制台窗口
            nullptr,                // lpEnvironment：继承父进程
            workDir,                // lpCurrentDirectory
            &si,
            &pi);

        if (!ok) {
            DWORD err = GetLastError();
            CloseHandle(hReadPipe);
            CloseHandle(hWritePipe);

            result.exitCode = 0xFFFFFFFF;
            result.errorMsg = "CreateProcess 失败 (代码 "
                            + std::to_string(err) + ")";
            Logger::instance().error(kLogModule,
                result.errorMsg + ": " + cmdLine);
            return result;
        }

        // 父进程不再需要写端；子进程退出后管道才会 EOF
        CloseHandle(hWritePipe);

        // ---- 4. 子线程读管道，按行拆分 ----
        std::thread reader([&]() {
            char buffer[4096];
            DWORD bytesRead = 0;
            std::string pending;

            while (ReadFile(hReadPipe, buffer,
                            sizeof(buffer) - 1, &bytesRead, nullptr)
                   && bytesRead > 0) {
                buffer[bytesRead] = '\0';
                pending.append(buffer, bytesRead);

                size_t pos = 0;
                while ((pos = pending.find('\n')) != std::string::npos) {
                    std::string line = pending.substr(0, pos);
                    if (!line.empty() && line.back() == '\r') line.pop_back();

                    result.output += line;
                    result.output += '\n';
                    if (onOutput) onOutput(line);

                    pending.erase(0, pos + 1);
                }
            }

            // 处理最后一行（没有换行结尾）
            if (!pending.empty()) {
                if (pending.back() == '\r') pending.pop_back();
                result.output += pending;
                result.output += '\n';
                if (onOutput) onOutput(pending);
            }
        });

        // ---- 5. 等进程退出 ----
        WaitForSingleObject(pi.hProcess, INFINITE);

        DWORD exitCode = 0;
        GetExitCodeProcess(pi.hProcess, &exitCode);

        // ---- 6. 等读线程结束（子进程退出后管道会 EOF） ----
        reader.join();

        // ---- 7. 清理句柄 ----
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
        CloseHandle(hReadPipe);

        result.exitCode = exitCode;

        Logger::instance().debug(kLogModule,
            "子进程退出: 退出码 " + std::to_string(exitCode));
        return result;
    }

       ProcessResult ProcessLauncher::launchLoader(
        const std::string& jre21Path,
        const std::string& loaderJarPath,
        const std::string& instanceName,
        const std::string& modsDir,
        const std::string& cacheDir,
        const std::string& versionsDir,
        const std::string& configPath,
        const std::string& logFilePath,
        std::function<void(const std::string&)> onOutput,
        const std::string& playerName,
        const std::string& playerUuid,
        bool disableMultiplayer) {

        // 按 02 号接口文档 2.1 节拼接命令行
        std::string cmd = "\"" + jre21Path + "\""
                        + " -jar \"" + loaderJarPath + "\""
                        + " --instance \"" + instanceName + "\""
                        + " --mods-dir \"" + modsDir + "\""
                        + " --cache-dir \"" + cacheDir + "\""
                        + " --versions-dir \"" + versionsDir + "\""
                        + " --config \"" + configPath + "\""
                        + " --log-file \"" + logFilePath + "\"";

        // 玩家身份：正版账号或离线身份，由启动流程决定
        if (!playerName.empty()) {
            cmd += " --player-name \"" + playerName + "\"";
        }
        if (!playerUuid.empty()) {
            cmd += " --uuid \"" + playerUuid + "\"";
        }

        // 多人游戏在启动器层面直接关闭，具体拦截由加载器/Mod 实现
        if (disableMultiplayer) {
            cmd += " --disable-multiplayer";
        }

        Logger::instance().info(kLogModule,
            "拉起加载器: " + instanceName);

        // 工作目录用 versionsDir（加载器要以此推导相对路径）
        return executeAndWait(cmd, versionsDir, onOutput);
    }

}