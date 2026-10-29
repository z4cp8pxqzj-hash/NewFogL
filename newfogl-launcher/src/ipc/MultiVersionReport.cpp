#include "ipc/MultiVersionReport.h"

#include <exception>

#include <nlohmann/json.hpp>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * MultiVersionReport.cpp - 多版本冲突报告解析实现
 *
 * 文档依据：03 号文档 7.2 节、04 号文档 13.5 节
 *
 * 职责：
 *   · 用 nlohmann-json 读取加载器写出的报告
 *   · 把 JSON 字段翻译成界面可直接使用的结构
 *
 * 依赖：
 *   · MultiVersionReport.h
 *   · FileUtil / Logger
 *   · nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        /**
         * 读取字符串字段
         *
         * @param object 对象
         * @param key    字段名
         * @return 字段值；不存在或类型不符返回空串
         */
        std::string readString(const nlohmann::json& object, const char* key) {
            if (!object.is_object()) return {};
            auto it = object.find(key);
            if (it == object.end() || !it->is_string()) return {};
            return it->get<std::string>();
        }

        /**
         * 读取布尔字段
         *
         * @param object   对象
         * @param key      字段名
         * @param fallback 缺省值
         * @return 字段值
         */
        bool readBool(const nlohmann::json& object,
                      const char* key,
                      bool fallback) {
            if (!object.is_object()) return fallback;
            auto it = object.find(key);
            if (it == object.end() || !it->is_boolean()) return fallback;
            return it->get<bool>();
        }

        /**
         * 读取整数字段
         *
         * @param object   对象
         * @param key      字段名
         * @param fallback 缺省值
         * @return 字段值
         */
        int readInt(const nlohmann::json& object,
                    const char* key,
                    int fallback) {
            if (!object.is_object()) return fallback;
            auto it = object.find(key);
            if (it == object.end() || !it->is_number_integer()) return fallback;
            return it->get<int>();
        }

        /**
         * 读取字符串数组
         *
         * @param object 对象
         * @param key    字段名
         * @return 字符串列表；不存在或类型不符返回空列表
         */
        std::vector<std::string> readStringArray(const nlohmann::json& object,
                                                 const char* key) {
            std::vector<std::string> values;
            if (!object.is_object()) return values;

            auto it = object.find(key);
            if (it == object.end() || !it->is_array()) return values;

            for (const auto& item : *it) {
                if (item.is_string()) {
                    values.push_back(item.get<std::string>());
                }
            }
            return values;
        }

        /**
         * 解析候选版本
         *
         * @param json 候选对象
         * @return 候选结构
         */
        MultiVersionCandidate parseCandidate(const nlohmann::json& json) {
            MultiVersionCandidate candidate;
            candidate.jarFile        = readString(json, "jarFile");
            candidate.jarPath        = readString(json, "jarPath");
            candidate.version        = readString(json, "version");
            candidate.recommended    = readBool(json, "recommended", false);
            candidate.satisfiesAll   = readBool(json, "satisfiesAll", false);
            candidate.satisfiedCount = readInt(json, "satisfiedCount", 0);
            candidate.requiredCount  = readInt(json, "requiredCount", 0);
            candidate.unsatisfied    = readStringArray(json, "unsatisfied");
            return candidate;
        }

        /**
         * 解析依赖方
         *
         * @param json 依赖方对象
         * @return 依赖方结构
         */
        MultiVersionDependent parseDependent(const nlohmann::json& json) {
            MultiVersionDependent dependent;
            dependent.modId               = readString(json, "modId");
            dependent.displayName         = readString(json, "displayName");
            dependent.jarFile             = readString(json, "jarFile");
            dependent.range               = readString(json, "range");
            dependent.mandatory           = readBool(json, "mandatory", true);
            dependent.recommendedSatisfies = readBool(json,
                                                     "recommendedSatisfies",
                                                     true);
            return dependent;
        }

    }  // namespace

    bool MultiVersionReport::load(const std::string& filePath,
                                  MultiVersionReport& report,
                                  std::string& error) {
        error.clear();

        if (!FileUtil::exists(filePath)) {
            error = "报告文件不存在: " + filePath;
            return false;
        }

        const std::string content = FileUtil::readFile(filePath);
        if (content.empty()) {
            error = "报告文件为空: " + filePath;
            return false;
        }

        try {
            const nlohmann::json json = nlohmann::json::parse(content);
            if (!json.is_object()) {
                error = "报告顶层不是 JSON 对象";
                return false;
            }

            report = MultiVersionReport();
            report.schemaVersion = readInt(json, "schemaVersion", 0);
            report.instance      = readString(json, "instance");

            auto conflictsIt = json.find("conflicts");
            if (conflictsIt == json.end() || !conflictsIt->is_array()) {
                error = "报告缺少 conflicts 数组";
                return false;
            }

            for (const auto& jsonConflict : *conflictsIt) {
                if (!jsonConflict.is_object()) continue;

                MultiVersionConflict conflict;
                conflict.loader               = readString(jsonConflict, "loader");
                conflict.loaderLabel          = readString(jsonConflict, "loaderLabel");
                conflict.modId                = readString(jsonConflict, "modId");
                conflict.displayName          = readString(jsonConflict, "displayName");
                conflict.recommendedJar       = readString(jsonConflict, "recommendedJar");
                conflict.recommendationReason = readString(jsonConflict,
                                                           "recommendationReason");

                auto candidatesIt = jsonConflict.find("candidates");
                if (candidatesIt != jsonConflict.end() && candidatesIt->is_array()) {
                    for (const auto& jsonCandidate : *candidatesIt) {
                        if (!jsonCandidate.is_object()) continue;

                        MultiVersionCandidate candidate =
                            parseCandidate(jsonCandidate);

                        // 路径缺失时退回文件名，界面再按实例 mods 目录拼接
                        if (candidate.jarPath.empty()) {
                            candidate.jarPath = candidate.jarFile;
                        }
                        conflict.candidates.push_back(candidate);
                    }
                }

                auto dependentsIt = jsonConflict.find("dependents");
                if (dependentsIt != jsonConflict.end() && dependentsIt->is_array()) {
                    for (const auto& jsonDependent : *dependentsIt) {
                        if (!jsonDependent.is_object()) continue;
                        conflict.dependents.push_back(parseDependent(jsonDependent));
                    }
                }

                // modid 或候选列表缺失的组无法处理，直接跳过
                if (conflict.modId.empty() || conflict.candidates.empty()) {
                    Logger::instance().warn(kLogModule,
                        "多版本报告跳过无效冲突组: " + filePath);
                    continue;
                }

                report.conflicts.push_back(conflict);
            }

            if (report.conflicts.empty()) {
                error = "报告中没有可处理的冲突组";
                return false;
            }

            Logger::instance().debug(kLogModule,
                "多版本报告解析成功，共 "
                + std::to_string(report.conflicts.size()) + " 组");
            return true;

        } catch (const std::exception& e) {
            error = std::string("JSON 解析失败: ") + e.what();
            Logger::instance().error(kLogModule,
                std::string("MultiVersionReport JSON 解析失败: ") + e.what());
            return false;
        }
    }

}  // namespace NewFogL
