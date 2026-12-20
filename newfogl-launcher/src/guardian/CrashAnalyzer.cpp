#include "guardian/CrashAnalyzer.h"

#include <cstring>
#include <sstream>
#include <vector>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * CrashAnalyzer.cpp - 崩溃原因分析实现
 *
 * 文档依据：04 号文档（启动器开发文档）8.2 节
 *
 * 职责：
 *   · 取日志末尾 100 行，逐行关键词匹配
 *   · 跳过模组探测可选类产生的 Error loading class 噪音
 *
 * 依赖：
 *   · CrashAnalyzer.h
 *   · FileUtil / Logger
 *   · <sstream> / <vector>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        // 只扫描末尾这么多行
        // 文档依据：04 号文档 8.2 节"读取日志文件最后 100 行"
        constexpr size_t kScanLines = 100;

        /**
         * 关键词 → 结论 的匹配表项
         */
        struct Rule {
            const char* keyword;
            const char* conclusion;
        };

        // 顺序即优先级：同一行命中多个关键词时，以先定义者为准
        // 文档依据：04 号文档 8.2 节
        const Rule kRules[] = {
            {"OutOfMemoryError",     "内存不足"},
            {"NoClassDefFoundError", "缺少依赖库"},
            {"MixinApplyError",      "模组 Mixin 冲突"},
            {"依赖缺失",             "缺少依赖"},
        };

        /**
         * 从异常行里取出缺失的类名
         *
         * @param line 日志行
         * @return 形如 javax/annotation/processing/Messager；取不到返回空串
         */
        std::string extractMissingClass(const std::string& line) {
            static const char* kMarkers[] = {
                "NoClassDefFoundError: ",
                "ClassNotFoundException: "
            };

            for (const char* marker : kMarkers) {
                const std::size_t pos = line.find(marker);
                if (pos == std::string::npos) continue;

                const std::size_t begin = pos + std::strlen(marker);
                std::size_t end = begin;
                while (end < line.size()) {
                    const char ch = line[end];
                    if (ch == ' ' || ch == '\r' || ch == '\n' || ch == '\t'
                        || ch == '(' || ch == ')' || ch == ',' || ch == ':') {
                        break;
                    }
                    ++end;
                }

                std::string name = line.substr(begin, end - begin);
                for (char& ch : name) {
                    if (ch == '.') ch = '/';
                }
                return name;
            }
            return "";
        }

        /**
         * 判断是否是模组探测可选类留下的噪音行
         *
         * 典型形式：
         *   [main/WARN]: Error loading class: net/coderbot/iris/Iris
         *   (java.lang.ClassNotFoundException: net.coderbot.iris.Iris)
         *
         * 这类行只说明某个可选模组没装，不代表游戏崩溃原因。
         *
         * @param line 日志行
         * @return 是可选类探测噪音返回 true
         */
        bool isOptionalClassProbe(const std::string& line) {
            const bool hasProbeText =
                line.find("Error loading class:") != std::string::npos;
            const bool hasMissingClass =
                line.find("ClassNotFoundException") != std::string::npos
                || line.find("NoClassDefFoundError") != std::string::npos;

            return hasProbeText && hasMissingClass;
        }

        /**
         * 判断类名是否属于 JDK 自身
         *
         * @param name 已转斜杠的类名
         * @return 属于 JDK 返回 true
         */
        bool isJdkClass(const std::string& name) {
            static const char* kPrefixes[] = {
                "java/", "javax/", "jdk/", "sun/", "com/sun/"
            };
            for (const char* prefix : kPrefixes) {
                const std::size_t len = std::strlen(prefix);
                if (name.size() >= len && name.compare(0, len, prefix) == 0) {
                    return true;
                }
            }
            return false;
        }

    }

    std::string CrashAnalyzer::fallbackMessage() {
        return "未能识别崩溃原因，请查看日志";
    }

    std::string CrashAnalyzer::analyze(const std::string& logFilePath) {
        // M09-013 修复：此前整文件读入内存后才取末尾 kScanLines 行，
        // 几十上百 MB 的日志会把内存顶高。现在只从尾部读固定窗口
        // （kScanLines 所需内容必在窗口内），文件不超窗口时与原行为一致
        constexpr unsigned long long kAnalyzeWindowBytes = 4ull * 1024 * 1024;
        std::string content = FileUtil::readFileTail(logFilePath,
                                                     kAnalyzeWindowBytes);
        if (content.empty()) {
            Logger::instance().warn(kLogModule,
                "CrashAnalyzer 读取日志失败或为空: " + logFilePath);
            return fallbackMessage();
        }

        // 拆成行
        std::vector<std::string> lines;
        {
            std::istringstream iss(content);
            std::string line;
            while (std::getline(iss, line)) {
                lines.push_back(line);
            }
        }

        // 只取末尾 kScanLines 行
        size_t begin = 0;
        if (lines.size() > kScanLines) {
            begin = lines.size() - kScanLines;
        }

        for (size_t i = begin; i < lines.size(); ++i) {
            // 缺的是 JDK 自身的类：说明是内置运行环境缺模块，
            // 不能报成"缺少依赖库"，否则用户会去排查 mod
            const std::string missing = extractMissingClass(lines[i]);
            if (!missing.empty() && isJdkClass(missing)) {
                Logger::instance().debug(kLogModule,
                    std::string("CrashAnalyzer 命中 JDK 类缺失: ") + missing);
                return "内置运行环境缺少模块（" + missing + "），请检查 runtime 目录";
            }

            // 可选类探测行在 JDK 类检查之后跳过：
            // 真缺 JDK 类时上面已经返回，走到这里的只剩模组自己的可选依赖
            if (isOptionalClassProbe(lines[i])) {
                Logger::instance().debug(kLogModule,
                    "CrashAnalyzer 跳过可选类探测行: " + lines[i]);
                continue;
            }

            for (const auto& rule : kRules) {
                if (lines[i].find(rule.keyword) != std::string::npos) {
                    Logger::instance().debug(kLogModule,
                        std::string("CrashAnalyzer 命中关键词: ")
                        + rule.keyword);
                    return rule.conclusion;
                }
            }
        }

        Logger::instance().debug(kLogModule,
            "CrashAnalyzer 未命中任何关键词: " + logFilePath);
        return fallbackMessage();
    }

}