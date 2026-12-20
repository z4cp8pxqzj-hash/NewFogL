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

        // 输出累积上限：加载器刷屏时不应无限占用内存
        constexpr size_t kMaxCapturedOutput = 1024ULL * 1024;

        /**
         * UTF-8 字符串转宽字符
         *
         * @param str UTF-8 编码的字符串
         * @return 宽字符字符串；失败返回空串
         *
         * 注意事项：
         *   · CreateProcessW 要求宽字符，且中文路径只有 W 版能正确处理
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

        /**
         * 对命令行做脱敏再写日志
         *
         * @param cmd 完整命令行
         * @return 隐藏敏感参数值后的文本
         *
         * 注意事项：
         *   · 加载器参数 --access-token 与游戏参数 --accessToken 都要遮住值，
         *     只替换参数名会把令牌明文留在日志里
         */
        std::string sanitizeCmdLine(const std::string& cmd) {
            std::string out = cmd;
            const char* keys[] = { "--accessToken", "--access-token" };
            for (const char* rawKey : keys) {
                const std::string key = rawKey;
                size_t pos = 0;
                while ((pos = out.find(key, pos)) != std::string::npos) {
                    size_t end = pos + key.size();
                    const size_t space = out.find(' ', end);
                    if (space != std::string::npos) {
                        size_t valueStart = out.find_first_not_of(' ', space);
                        if (valueStart != std::string::npos) {
                            if (out[valueStart] == '"') {
                                const size_t close = out.find('"', valueStart + 1);
                                end = (close == std::string::npos) ? out.size() : close + 1;
                            } else {
                                end = out.find(' ', valueStart);
                                if (end == std::string::npos) end = out.size();
                            }
                        }
                    }
                    out.replace(pos, end - pos, key + "=***");
                    pos += key.size() + 4;
                }
            }
            return out;
        }

        /**
         * 检查命令行参数是否含有会破坏引号边界的字符
         *
         * @param value 参数值
         * @return 含非法字符返回 true
         *
         * 注意事项：
         *   · 参数统一用双引号包裹，值内出现双引号会截断参数边界，
         *     等于允许调用方注入额外参数
         */
        bool hasUnsafeArgChar(const std::string& value) {
            for (char c : value) {
                if (c == '"' || c == '\r' || c == '\n' || c == '\0') return true;
            }
            return false;
        }
    }

    ProcessResult ProcessLauncher::executeAndWait(
        const std::string& cmdLine,
        const std::string& workingDir,
        std::function<void(const std::string&)> onOutput,
        std::function<void(unsigned long pid)> onStarted) {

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
        STARTUPINFOW si = {};
        si.cb          = sizeof(si);
        si.dwFlags     = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
        si.wShowWindow = SW_HIDE;
        si.hStdInput   = nullptr;
        si.hStdOutput  = hWritePipe;
        si.hStdError   = hWritePipe;   // stderr 合并到 stdout

        // ---- 3. CreateProcessW 需要可写的宽字符命令行缓冲区 ----
        const std::wstring wideCmd = toWide(cmdLine);
        const std::wstring wideDir = toWide(workingDir);
        std::vector<wchar_t> cmdBuf(wideCmd.begin(), wideCmd.end());
        cmdBuf.push_back(L'\0');

        PROCESS_INFORMATION pi = {};
        BOOL ok = CreateProcessW(
            nullptr,                // lpApplicationName：从命令行推断
            cmdBuf.data(),          // lpCommandLine：可写拷贝
            nullptr,                // lpProcessAttributes
            nullptr,                // lpThreadAttributes
            TRUE,                   // bInheritHandles
            CREATE_NO_WINDOW,       // 不显示控制台窗口
            nullptr,                // lpEnvironment：继承父进程
            wideDir.empty() ? nullptr : wideDir.c_str(),  // lpCurrentDirectory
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
                result.errorMsg + ": " + sanitizeCmdLine(cmdLine));
            return result;
        }

        // 父进程不再需要写端；子进程退出后管道才会 EOF
        CloseHandle(hWritePipe);

        // 把 PID 交给守护模块：内存监控与精准关闭都靠它，
        // 不通过映像名猜测，绝不误伤用户其它 java 进程
        if (onStarted) {
            onStarted(pi.dwProcessId);
        }

        // ---- 4. 子线程读管道，按行拆分 ----
        std::thread reader([&]() {
            char buffer[4096];
            DWORD bytesRead = 0;
            std::string pending;

            // 超限时保留尾部：长局崩溃信息通常在最后，
            // 只保留头部会把真正有用的堆栈截掉
            auto appendCaptured = [&result](const std::string& line) {
                result.output += line;
                result.output += '\n';

                if (result.output.size() <= kMaxCapturedOutput) return;

                const size_t cut =
                    result.output.size() - kMaxCapturedOutput;
                const size_t newline = result.output.find('\n', cut);
                result.output.erase(
                    0, newline == std::string::npos ? cut : newline + 1);
            };

            while (ReadFile(hReadPipe, buffer,
                            sizeof(buffer) - 1, &bytesRead, nullptr)
                   && bytesRead > 0) {
                buffer[bytesRead] = '\0';
                pending.append(buffer, bytesRead);

                size_t pos = 0;
                while ((pos = pending.find('\n')) != std::string::npos) {
                    std::string line = pending.substr(0, pos);
                    if (!line.empty() && line.back() == '\r') line.pop_back();

                    // 只保留上限内的内容，避免加载器刷屏撑爆内存
                    appendCaptured(line);
                    if (onOutput) onOutput(line);

                    pending.erase(0, pos + 1);
                }
            }

            // 处理最后一行（没有换行结尾）
            if (!pending.empty()) {
                if (pending.back() == '\r') pending.pop_back();
                appendCaptured(pending);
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
        const std::string& newfogLoaderJavaPath,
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
        const std::string& accessToken,
        const std::string& userType,
        bool disableMultiplayer,
        int allocMB,
        const std::string& jvmArgs,
        const std::string& gameArgs,
        const std::string& gameJavaPath,
        std::function<void(unsigned long pid)> onStarted) {

        // 先校验所有进入命令行的值，防止引号截断造成参数注入
        ProcessResult guard;
        const std::string* values[] = {
            &newfogLoaderJavaPath, &loaderJarPath, &instanceName, &modsDir,
            &cacheDir, &versionsDir, &configPath, &logFilePath,
            &playerName, &playerUuid, &accessToken, &userType,
            &jvmArgs, &gameArgs, &gameJavaPath
        };
        for (const std::string* value : values) {
            if (hasUnsafeArgChar(*value)) {
                guard.exitCode = 0xFFFFFFFF;
                guard.errorMsg = "启动参数包含非法字符，已中止";
                Logger::instance().error(kLogModule, guard.errorMsg);
                return guard;
            }
        }

        // 按 02 号接口文档 2.1 节拼接命令行
        std::string cmd = "\"" + newfogLoaderJavaPath + "\"";

        // JVM 参数必须位于 -jar 之前，否则会被当成程序参数传给加载器
        if (allocMB > 0) {
            cmd += " -Xmx" + std::to_string(allocMB) + "M";
        }
        if (!jvmArgs.empty()) {
            cmd += " " + jvmArgs;
        }

        // --mc-dir 有意不传（M09-024 核对结论）：加载器 LoaderPaths 由
        // versionsDir 推导 .minecraft 根 = versionsDir 的父目录的父目录，
        // 而启动器给的正是 <mcDir>\versions\<实例名>（PathResolver::getInstanceDir），
        // 推导结果与启动器目录结构一致，无需覆盖。
        // 该参数保留给"实例目录不是这个形状"的外部启动器显式指定
        cmd += " -jar \"" + loaderJarPath + "\""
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
        // 正版会话凭据：加载器据此生成游戏的 --accessToken / --userType，
        // 缺了就只能按离线身份启动
        if (!accessToken.empty()) {
            cmd += " --access-token \"" + accessToken + "\"";
            cmd += " --user-type \"" + userType + "\"";
        }

        // 多人游戏在启动器层面直接关闭，具体拦截由加载器/Mod 实现
        if (disableMultiplayer) {
            cmd += " --disable-multiplayer";
        }

        // 游戏本体所用 Java：用户指定完整 JDK 时优先，加载器据此拉起 MC
        if (!gameJavaPath.empty()) {
            cmd += " --game-java \"" + gameJavaPath + "\"";
        }

        // 游戏参数追加在末尾，由加载器原样传给游戏
        if (!gameArgs.empty()) {
            cmd += " " + gameArgs;
        }

        Logger::instance().info(kLogModule,
            "拉起 NewFog 加载器: " + instanceName);

        // 工作目录用 versionsDir（加载器要以此推导相对路径）
        return executeAndWait(cmd, versionsDir, onOutput, onStarted);
    }

}