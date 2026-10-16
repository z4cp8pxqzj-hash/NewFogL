#include "Logger.h"

#include <ctime>
#include <chrono>
#include <iomanip>
#include <sstream>
#include <iostream>

/**
 * Logger.cpp - 日志系统实现
 *
 * 文档依据：04 号文档（启动器开发文档）15.1 节
 *
 * 职责：
 *   · 实现 Logger.h 声明的方法
 *   · 时间戳格式化、级别转字符串
 *   · 控制台输出过滤（白名单）
 *   · 文件写入 + UI 回调转发
 *
 * 不负责：
 *   · 日志轮转（由 LogRotator 负责，尚未实现）
 *
 * 依赖：
 *   · Logger.h
 *   · <ctime> / <chrono> / <iomanip> / <sstream> / <iostream>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    Logger& Logger::instance() {
        static Logger inst;
        return inst;
    }

    void Logger::init(const std::string& logPath, bool debugEnabled) {
        std::lock_guard<std::mutex> lock(mutex_);

        debugEnabled_ = debugEnabled;

        // 确保父目录存在（由调用方保证；这里只打开文件）
        file_.open(logPath, std::ios::out | std::ios::app);
        if (!file_.is_open()) {
            std::cerr << "[Logger] 无法打开日志文件: " << logPath << std::endl;
            initialized_ = false;
            return;
        }

        initialized_ = true;
    }

    void Logger::close() {
        std::lock_guard<std::mutex> lock(mutex_);
        if (file_.is_open()) {
            file_.flush();
            file_.close();
        }
        initialized_ = false;
    }

    void Logger::setDebugEnabled(bool enabled) {
        std::lock_guard<std::mutex> lock(mutex_);
        debugEnabled_ = enabled;
    }

    void Logger::setUiCallback(std::function<void(const std::string&)> callback) {
        std::lock_guard<std::mutex> lock(mutex_);
        uiCallback_ = std::move(callback);
    }

    void Logger::setConsoleFilter(const std::vector<std::string>& modules) {
        std::lock_guard<std::mutex> lock(mutex_);
        consoleFilter_ = modules;
    }

    // ============ 便捷方法 ============
    void Logger::debug(const std::string& module, const std::string& message) {
        if (!debugEnabled_) return;
        write(LogLevel::DEBUG, module, message);
    }

    void Logger::info(const std::string& module, const std::string& message) {
        write(LogLevel::INFO, module, message);
    }

    void Logger::warn(const std::string& module, const std::string& message) {
        write(LogLevel::WARN, module, message);
    }

    void Logger::error(const std::string& module, const std::string& message) {
        write(LogLevel::ERROR, module, message);
    }

    void Logger::fatal(const std::string& module, const std::string& message) {
        write(LogLevel::FATAL, module, message);
    }

    // ============ 核心写入 ============
    void Logger::write(LogLevel level,
                       const std::string& module,
                       const std::string& message) {
        std::string line = "[" + formatTimestamp() + "] "
                         + "[" + levelToString(level) + "] "
                         + "[" + module + "] "
                         + message;

        std::lock_guard<std::mutex> lock(mutex_);

        // 1) 写文件：所有模块、所有级别都写
        if (file_.is_open()) {
            file_ << line << std::endl;
            file_.flush();
        }

        // 2) 写控制台：白名单过滤（04 号文档 15.1 节）
        //    只有模块名出现在 consoleFilter_ 里才输出
        for (const auto& m : consoleFilter_) {
            if (m == module) {
                std::cout << line << std::endl;
                break;
            }
        }

        // 3) UI 回调：所有日志都转发
        if (uiCallback_) {
            uiCallback_(line);
        }
    }

    // ============ 辅助 ============
    std::string Logger::formatTimestamp() const {
        auto now = std::chrono::system_clock::now();
        std::time_t t = std::chrono::system_clock::to_time_t(now);

        std::tm tm_buf{};
        // MSVC 用 localtime_s；GCC/Clang 用 localtime_r
        localtime_s(&tm_buf, &t);

        std::ostringstream oss;
        oss << std::put_time(&tm_buf, "%Y-%m-%d %H:%M:%S");
        return oss.str();
    }

    std::string Logger::levelToString(LogLevel level) const {
        switch (level) {
            case LogLevel::DEBUG: return "DEBUG";
            case LogLevel::INFO:  return "INFO";
            case LogLevel::WARN:  return "WARN";
            case LogLevel::ERROR: return "ERROR";
            case LogLevel::FATAL: return "FATAL";
            default:              return "UNKNOWN";
        }
    }

}