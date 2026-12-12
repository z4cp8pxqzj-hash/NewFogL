#pragma once

#include <string>

/**
 * Daemon.h - 无界面后台启动进程
 *
 * 文档依据：04 号文档（启动器开发文档）7.1 节（子进程拉起）
 *
 * 职责：
 *   · 识别并执行 --daemon 模式：没有窗口，跑完整的启动流程并看护游戏进程
 *   · 供 UI 进程以"脱离父子绑定"的方式拉起自己（Detached）
 *
 * 不负责：
 *   · 启动阶段的具体算法（由 app/LaunchFlow 负责）
 *   · 游戏进程的终止细节（由 process/ProcessKiller 负责）
 *   · 界面渲染（本进程不创建任何窗口）
 *
 * 依赖：
 *   · app/LaunchFlow - 启动流程本体
 *   · core/Logger、core/PathResolver - 日志与路径
 *
 * 被依赖：
 *   · main.cpp - 进入 --daemon 分支
 *   · ui/MainWindow - 点"启动"时拉起后台进程
 *
 * 为什么要有这一层：
 *   · 界面只是入口，玩家随时可能关掉启动器
 *   · 游戏进程与加载器必须由独立的后台进程看护，否则界面一关，
 *     管道断开、日志线程消失，游戏就失去管理
 *
 * 说明：
 *   · UI 用 DETACHED_PROCESS 拉起本进程，不继承控制台与句柄
 *   · 后台进程的日志写到 logs\daemon.log，与界面日志分开，避免两个进程
 *     同时写同一个文件
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class Daemon {
    public:
        /**
         * 是否以 --daemon 启动
         *
         * @param argc 参数个数
         * @param argv 参数数组
         * @return 命令行里有 --daemon 返回 true
         */
        static bool isDaemonMode(int argc, char* argv[]);

        /**
         * 运行后台模式
         *
         * 说明：
         *   · 必须在创建 QApplication 之前调用，本模式不加载界面与平台插件
         *   · 实例名取 --daemon 之后的第一个非选项参数；缺省用 activeInstance
         *
         * @param argc 参数个数
         * @param argv 参数数组
         * @return 进程退出码
         */
        static int run(int argc, char* argv[]);

        /**
         * 以脱离方式拉起后台进程
         *
         * 说明：
         *   · DETACHED_PROCESS：后台进程没有控制台，UI 关闭也不影响它
         *   · CREATE_BREAKAWAY_FROM_JOB：UI 若被放进 Job 对象，
         *     默认会连子进程一起杀；breakaway 让游戏活下来
         *   · 不继承任何句柄，管道不会因为 UI 退出而断
         *
         * @param instanceName 实例名
         * @param error        输出参数：失败原因
         * @return 拉起成功返回 true
         */
        static bool spawnDetached(const std::string& instanceName, std::string& error);

        /**
         * 后台日志路径
         *
         * @return logs\daemon.log 的绝对路径
         */
        static std::string logFilePath();

    private:
        Daemon() = delete;

        /**
         * 从命令行取实例名
         *
         * @param argc 参数个数
         * @param argv 参数数组
         * @return 实例名；没给时返回空串
         */
        static std::string instanceNameFrom(int argc, char* argv[]);

        /**
         * 当前可执行文件路径
         *
         * @return 绝对路径；取不到返回空串
         */
        static std::string exePath();
    };

}
