#pragma once

#include <string>

/**
 * CrashDetector.h - 崩溃类型判定
 *
 * 文档依据：04 号文档（启动器开发文档）8.1 节
 *
 * 职责：
 *   · 把加载器进程的退出码翻译成 CrashType
 *   · 提供 CrashType 的可读名称（用于日志和弹窗标题）
 *
 * 不负责：
 *   · 分析崩溃原因（由 CrashAnalyzer 负责）
 *   · 显示弹窗（由 CrashDialog 负责）
 *
 * 依赖：
 *   · 无（纯函数）
 *
 * 被依赖：
 *   · main 流程 - 加载器退出后调用 detect
 *   · CrashAnalyzer - 用 CrashType 决定查什么关键词
 *   · CrashDialog - 用 CrashType 决定弹窗标题
 *
 * 说明：
 *   · 退出码定义见 04 号文档 7.1 节 / 03 号文档 14.3 节
 *   · 退出码用 unsigned long 而不是 DWORD，与 ProcessResult::exitCode 类型一致
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 崩溃类型
     *
     * 文档依据：04 号文档 8.1 节
     *
     * 枚举值：
     *   · NONE                - 正常退出（退出码 0）
     *   · PREFLIGHT_FAILED    - 静态预检失败（退出码 1）
     *   · RESOLVE_FAILED      - 依赖解析失败（退出码 2）
     *   · DEPLOY_FAILED       - 部署失败（退出码 3）
     *   · SANDBOX_FAILED      - 沙盒规划失败（退出码 4）
     *   · INTERNAL_ERROR      - 加载器内部错误（退出码 5）
     *   · PARAM_ERROR         - 参数错误（退出码 6）
     *   · GAME_LAUNCH_FAILED  - 游戏进程拉起失败（退出码 7）
     *   · INSTALL_FAILED      - 三大加载器安装失败（退出码 8）
     *   · GAME_CRASHED        - 游戏异常退出（退出码 9，原始码见日志）
     *   · UNKNOWN             - 未识别的退出码
     */
    enum class CrashType {
        NONE,
        PREFLIGHT_FAILED,
        RESOLVE_FAILED,
        DEPLOY_FAILED,
        SANDBOX_FAILED,
        INTERNAL_ERROR,
        PARAM_ERROR,
        GAME_LAUNCH_FAILED,
        INSTALL_FAILED,
        GAME_CRASHED,
        UNKNOWN
    };

    /**
     * 崩溃类型判定器
     *
     * 文档依据：04 号文档 8.1 节
     */
    class CrashDetector {
    public:
        /**
         * 根据退出码判定崩溃类型
         *
         * 文档依据：04 号文档 8.1 节
         *
         * @param exitCode 进程退出码
         * @return 对应的 CrashType；未识别的返回 UNKNOWN
         */
        static CrashType detect(unsigned long exitCode);

        /**
         * 取得 CrashType 的中文名称
         *
         * 用途：日志输出、弹窗标题、调试
         *
         * @param type 崩溃类型
         * @return 中文名称
         */
        static std::string toString(CrashType type);
    };

}