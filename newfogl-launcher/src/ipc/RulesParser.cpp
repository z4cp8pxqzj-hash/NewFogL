#include "ipc/RulesParser.h"

#include <nlohmann/json.hpp>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * RulesParser.cpp - 启动计划解析实现
 *
 * 文档依据：02 号接口文档 5.1 ~ 5.4 节
 *
 * 职责：
 *   · 用 nlohmann-json 读取并提取字段
 *
 * 依赖：
 *   · RulesParser.h
 *   · FileUtil / Logger
 *   · nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    bool RulesParser::load(const std::string& filePath, LoadRules& rules) {
        if (!FileUtil::exists(filePath)) {
            Logger::instance().error(kLogModule,
                "RulesParser 文件不存在: " + filePath);
            return false;
        }

        std::string content = FileUtil::readFile(filePath);
        if (content.empty()) {
            Logger::instance().error(kLogModule,
                "RulesParser 文件为空: " + filePath);
            return false;
        }

        try {
            nlohmann::json j = nlohmann::json::parse(content);

            // 1. 提取基础字段
            rules.instanceName  = j.value("instanceName", "");
            rules.gameVersion   = j.value("gameVersion", "");
            rules.loader        = j.value("loader", "");
            rules.loaderVersion = j.value("loaderVersion", "");
            rules.javaVersion   = j.value("javaVersion", 17);
            rules.javaPath      = j.value("javaPath", "");
            rules.scriptPath    = j.value("scriptPath", "");

            // 2. 统计信息（仅用于展示）
            if (j.contains("sandboxes") && j["sandboxes"].is_array()) {
                rules.sandboxCount = static_cast<int>(j["sandboxes"].size());
            }
            if (j.contains("loadOrder") && j["loadOrder"].is_array()) {
                rules.loadOrderCount = static_cast<int>(j["loadOrder"].size());
            }
            if (j.contains("cycleGroups") && j["cycleGroups"].is_array()) {
                rules.cycleGroupCount = static_cast<int>(j["cycleGroups"].size());
            }

            // 3. 基础校验
            if (rules.gameVersion != "1.20.1") {
                Logger::instance().error(kLogModule,
                    "RulesParser gameVersion 错误: " + rules.gameVersion);
                return false;
            }
            if (rules.scriptPath.empty()) {
                Logger::instance().error(kLogModule,
                    "RulesParser 缺少 scriptPath");
                return false;
            }

            // 4. 输出调试信息
            Logger::instance().debug(kLogModule,
                "RulesParser 解析成功: " + rules.scriptPath);
            Logger::instance().debug(kLogModule,
                "  -> 沙盒数量: " + std::to_string(rules.sandboxCount)
                + ", 加载顺序: " + std::to_string(rules.loadOrderCount)
                + ", 环组: " + std::to_string(rules.cycleGroupCount));

            return true;

        } catch (const std::exception& e) {
            Logger::instance().error(kLogModule,
                std::string("RulesParser JSON 解析失败: ") + e.what());
            return false;
        }
    }

}