#pragma once

#include <string>
#include <functional>

/**
 * ProcessLauncher.h - 子进程拉起与 stdout 捕获
 *
 * 文档依据：04 号文档（启动器开发文档）7.1 节
 *
 * 职责：
 *   · 用 CreateProcessA 拉起子进程
 *   · 通过匿名管道捕获子进程的 stdout + stderr
 *   · 通过回调把每一行实时转发给调用方
 *   · 等待进程退出，返回退出码和完整输出
 *
 * 不负责：
 *   · 判断拉起的是加载器还是游戏（由调用方决定）
 *   · 进程存活监控（由 ProcessMonitor 负责）
 *   · 强制终止（由 ProcessKiller 负责）
 *   · stdout 内容解析（由 ipc/StateParser 负责）
 *
 * 依赖：
 *   · <windows.h>（.cpp 内，.h 保持干净）
 *   · <thread>
 *   · Logger
 *
 * 被依赖：
 *   · app/LaunchFlow - 启动流程拉起加载器
 *
 * 说明：
 *   · exitCode 用 unsigned long 而不是 DWORD，避免 .h 暴露 <windows.h>
 *   · onOutput 回调在子线程中执行，调用方需自行考虑线程安全
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 子进程执行结果
     *
     * 文档依据：04 号文档 7.1 节
     */
    struct ProcessResult {
        unsigned long exitCode = 0;    // 退出码；启动失败时为 0xFFFFFFFF
        std::string   output;          // 完整 stdout（每行含换行）
        std::string   errorMsg;        // 启动失败时的错误描述；成功为空
    };

    class ProcessLauncher {
    public:
        /**
         * 执行任意命令行，捕获 stdout/stderr，等待退出
         *
         * 文档依据：04 号文档 7.1 节
         *
         * @param cmdLine    完整命令行（含引号转义）
         * @param workingDir 工作目录；空字符串表示继承当前目录
         * @param onOutput   每读到一行时回调，可为空
         * @param onStarted  进程创建成功后回调，参数是 PID；可为空
         * @return 进程执行结果
         *
         * 注意事项：
         *   · cmdLine 会被 Windows 修改，本方法内部做可写拷贝
         *   · 子进程 stdout 与 stderr 合并到同一条管道
         *   · 子进程不显示控制台窗口（CREATE_NO_WINDOW）
         *   · 回调在子线程中执行，不要在里面做耗时操作
         *   · onStarted 在调用线程中立即执行，用于把 PID 交给守护模块
         */
        static ProcessResult executeAndWait(
            const std::string& cmdLine,
            const std::string& workingDir,
            std::function<void(const std::string&)> onOutput,
            std::function<void(unsigned long pid)> onStarted = nullptr);

        /**
         * 拉起 New Fog 加载器
         *
         * 文档依据：04 号文档 7.1 节、02 号接口文档 2.1 节
         *
         * @param newfogLoaderJavaPath NewFog 加载器所用 java.exe 路径
         *                            （默认 jre-21，三层兜底后可能是本机 Java 21+）
         * @param loaderJarPath      newfog-loader.jar 路径
         * @param instanceName       实例名
         * @param modsDir            mod 源目录
         * @param cacheDir           缓存目录
         * @param versionsDir        versions 目录
         * @param configPath         instance.json 路径
         * @param logFilePath        日志文件路径
         * @param onOutput           每行输出回调，可为空
         * @param playerName         玩家名；为空则不追加该参数
         * @param playerUuid         玩家 UUID；为空则不追加该参数
         * @param accessToken        Minecraft 访问令牌；为空则按离线会话启动
         * @param userType           用户类型：正版 msa，离线 legacy
         * @param disableMultiplayer 是否要求加载器禁用游戏内多人
         * @param allocMB            内存分配（MB）；小于等于 0 时不追加 -Xmx
         * @param jvmArgs            额外的 JVM 参数，位于 -jar 之前
         * @param gameArgs           额外的游戏参数，追加在命令行末尾
         * @param gameJavaPath       游戏本体所用 java.exe；为空则不追加 --game-java
         * @param onStarted          进程创建成功后回调 PID；可为空
         * @return 执行结果
         *
         * 注意事项：
         *   · 命令行参数按 02 号接口文档 2.1 节拼接
         *   · 所有含空格的路径用双引号包住
         *   · 工作目录设为 versionsDir
         */
        static ProcessResult launchLoader(
            const std::string& newfogLoaderJavaPath,
            const std::string& loaderJarPath,
            const std::string& instanceName,
            const std::string& modsDir,
            const std::string& cacheDir,
            const std::string& versionsDir,
            const std::string& configPath,
            const std::string& logFilePath,
            std::function<void(const std::string&)> onOutput,
            const std::string& playerName = "",
            const std::string& playerUuid = "",
            const std::string& accessToken = "",
            const std::string& userType = "legacy",
            bool disableMultiplayer = false,
            int allocMB = 0,
            const std::string& jvmArgs = "",
            const std::string& gameArgs = "",
            const std::string& gameJavaPath = "",
            std::function<void(unsigned long pid)> onStarted = nullptr);
    };

}