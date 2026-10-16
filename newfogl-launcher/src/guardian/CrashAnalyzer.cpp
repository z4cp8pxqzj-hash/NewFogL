#include "guardian/CrashAnalyzer.h"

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

    }

    std::string CrashAnalyzer::fallbackMessage() {
        return "未能识别崩溃原因，请查看日志";
    }

    std::string CrashAnalyzer::analyze(const std::string& logFilePath) {
        std::string content = FileUtil::readFile(logFilePath);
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