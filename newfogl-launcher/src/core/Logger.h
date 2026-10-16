#pragma once

#include <string>
#include <fstream>
#include <mutex>
#include <functional>
#include <vector>

// Windows 系统头（<windows.h> 等）把 ERROR 定义为宏（值为 0），
// 会破坏下面的 LogLevel::ERROR 枚举值。此处取消该宏，
// 保证枚举名可用。NewFogL 自身不使用 ERROR 宏，取消无副作用。
#ifdef ERROR
#undef ERROR
#endif

/**
 * Logger.h - 日志系统
 *
 * 文档依据：04 号文档（启动器开发文档）15.1 节
 *
 * 职责：
 *   · 统一的日志输出：格式 [时间戳] [级别] [模块] 消息
 *   · 写入文件（C++ 启动器无控制台时仍记录）
 *   · 控制台输出过滤（白名单模式，只输出指定模块）
 *   · 通过回调转发到 UI（如果已注册）
 *   · 线程安全
 *
 * 不负责：
 *   · 日志轮转（由 LogRotator 负责，尚未实现）
 *   · 日志文件路径推导（由 PathResolver 负责）
 *
 * 依赖：
 *   · 标准库 <string> / <fstream> / <mutex> / <functional> / <vector>
 *
 * 被依赖：
 *   · 所有需要记录日志的模块
 *
 * 格式：
 *   · 时间戳：yyyy-MM-dd HH:mm:ss（精确到秒）
 *   · 级别：DEBUG / INFO / WARN / ERROR / FATAL
 *   · 模块：UI / Config / Instance / Scanner / PreFlight /
 *           Resolver / Arbiter / Deploy / Launcher / Game
 *
 * 单例：
 *   · 全局唯一实例
 *   · Logger::instance().info("Launcher", "...")
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    enum class LogLevel {
        DEBUG,
        INFO,
        WARN,
        ERROR,
        FATAL
    };

    class Logger {
    public:
        // ============ 单例访问 ============
        static Logger& instance();

        // 禁止拷贝
        Logger(const Logger&) = delete;
        Logger& operator=(const Logger&) = delete;

        // ============ 初始化 / 关闭 ============
        /**
         * 初始化日志文件
         *
         * @param logPath 日志文件路径
         * @param debugEnabled 是否输出 DEBUG 级
         */
        void init(const std::string& logPath, bool debugEnabled = true);

        /** 关闭日志文件 */
        void close();

        // ============ 控制台过滤 ============
        /**
         * 设置控制台输出白名单（覆盖默认规则）
         *
         * 文档依据：04 号文档 15.1 节
         *
         * @param modules 允许输出到控制台的模块名列表
         *
         * 注意事项：
         *   · 白名单模式：只有列表内的模块才输出到控制台
         *   · 传空列表表示"谁都不输出"
         *   · 不调用本方法时使用默认规则（见 .cpp 中的成员初始值）
         *   · 文件日志和 UI 回调不受本方法影响
         */
        void setConsoleFilter(const std::vector<std::string>& modules);

        // ============ 日志写入 ============
        void debug(const std::string& module, const std::string& message);
        void info(const std::string& module, const std::string& message);
        void warn(const std::string& module, const std::string& message);
        void error(const std::string& module, const std::string& message);
        void fatal(const std::string& module, const std::string& message);

        // ============ UI 回调 ============
        /**
         * 注册 UI 回调，每次写日志时调用
         * UI 层用它来实时显示日志
         */
        void setUiCallback(std::function<void(const std::string&)> callback);

        // ============ 设置 ============
        void setDebugEnabled(bool enabled);

    private:
        Logger() = default;

        void write(LogLevel level,
                   const std::string& module,
                   const std::string& message);

        std::string formatTimestamp() const;
        std::string levelToString(LogLevel level) const;

        std::ofstream file_;
        std::mutex mutex_;
        bool debugEnabled_ = true;
        bool initialized_ = false;

        // 控制台输出白名单，默认按 04 号文档 15.1 节规则：
        // UI / Config / Instance 不输出到控制台，其余输出
        std::vector<std::string> consoleFilter_ = {
            "Scanner", "PreFlight", "Resolver", "Arbiter",
            "Deploy", "Launcher", "Game"
        };

        std::function<void(const std::string&)> uiCallback_;
    };

}