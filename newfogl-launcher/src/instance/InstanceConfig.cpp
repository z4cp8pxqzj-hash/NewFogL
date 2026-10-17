#include "instance/InstanceConfig.h"

#include <nlohmann/json.hpp>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * InstanceConfig.cpp - 实例配置读写实现
 *
 * 文档依据：04 号文档（启动器开发文档）12.1 节
 *
 * 职责：
 *   · 用 nlohmann-json 解析 / 序列化 instance.json
 *   · 字段缺失时用默认值补全
 *
 * 依赖：
 *   · InstanceConfig.h
 *   · FileUtil / Logger
 *   · nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Instance";

        /**
         * 安全取字符串字段，缺失或类型不符时返回默认值
         */
        std::string getString(const nlohmann::json& j,
                              const char* key,
                              const std::string& def) {
            if (!j.contains(key) || !j[key].is_string()) return def;
            return j[key].get<std::string>();
        }

        /**
         * 安全取整数字段
         */
        int getInt(const nlohmann::json& j, const char* key, int def) {
            if (!j.contains(key) || !j[key].is_number_integer()) return def;
            return j[key].get<int>();
        }

        /**
         * 安全取布尔字段
         */
        bool getBool(const nlohmann::json& j, const char* key, bool def) {
            if (!j.contains(key) || !j[key].is_boolean()) return def;
            return j[key].get<bool>();
        }

    }

    InstanceConfig InstanceConfigIO::load(const std::string& path) {
        InstanceConfig cfg;

        if (!FileUtil::exists(path)) {
            Logger::instance().warn(kLogModule,
                "实例配置文件不存在，使用默认值: " + path);
            return cfg;
        }

        std::string content = FileUtil::readFile(path);
        if (content.empty()) {
            Logger::instance().warn(kLogModule,
                "实例配置文件为空，使用默认值: " + path);
            return cfg;
        }

        nlohmann::json j;
        try {
            j = nlohmann::json::parse(content);
        } catch (const std::exception& e) {
            Logger::instance().error(kLogModule,
                std::string("实例配置解析失败，使用默认值: ") + e.what());
            return cfg;
        }

        cfg.instanceName  = getString(j, "instanceName",  cfg.instanceName);
        cfg.gameVersion   = getString(j, "gameVersion",   cfg.gameVersion);
        cfg.loader        = getString(j, "loader",        cfg.loader);
        cfg.loaderVersion = getString(j, "loaderVersion", cfg.loaderVersion);
        cfg.javaVersion   = getInt   (j, "javaVersion",   cfg.javaVersion);
        cfg.javaPath      = getString(j, "javaPath",      cfg.javaPath);
        cfg.maxMemory     = getString(j, "maxMemory",     cfg.maxMemory);
        cfg.minMemory     = getString(j, "minMemory",     cfg.minMemory);

        // ---- jvmArgs ----
        if (j.contains("jvmArgs") && j["jvmArgs"].is_array()) {
            for (const auto& v : j["jvmArgs"]) {
                if (v.is_string()) {
                    cfg.jvmArgs.push_back(v.get<std::string>());
                }
            }
        }

        // ---- javaErrorPrompt ----
        if (j.contains("javaErrorPrompt") && j["javaErrorPrompt"].is_object()) {
            const auto& jp = j["javaErrorPrompt"];
            cfg.javaErrorPrompt.showVersionConflict =
                getBool(jp, "showVersionConflict",
                        cfg.javaErrorPrompt.showVersionConflict);
            cfg.javaErrorPrompt.showMissingJava =
                getBool(jp, "showMissingJava",
                        cfg.javaErrorPrompt.showMissingJava);
            cfg.javaErrorPrompt.showLoaderIncompatible =
                getBool(jp, "showLoaderIncompatible",
                        cfg.javaErrorPrompt.showLoaderIncompatible);
            cfg.javaErrorPrompt.showModJavaMismatch =
                getBool(jp, "showModJavaMismatch",
                        cfg.javaErrorPrompt.showModJavaMismatch);
        }

        cfg.javaConflictResolved =
            getBool(j, "javaConflictResolved", cfg.javaConflictResolved);
        cfg.lastLaunched = getString(j, "lastLaunched", cfg.lastLaunched);
        cfg.lastResult   = getString(j, "lastResult",   cfg.lastResult);

        Logger::instance().debug(kLogModule,
            "实例配置加载成功: " + path);
        return cfg;
    }

    bool InstanceConfigIO::save(const std::string& path,
                                const InstanceConfig& config) {
        nlohmann::json j;

        j["instanceName"]  = config.instanceName;
        j["gameVersion"]   = config.gameVersion;
        j["loader"]        = config.loader;
        j["loaderVersion"] = config.loaderVersion;
        j["javaVersion"]   = config.javaVersion;
        j["javaPath"]      = config.javaPath;
        j["maxMemory"]     = config.maxMemory;
        j["minMemory"]     = config.minMemory;
        j["jvmArgs"]       = config.jvmArgs;

        j["javaErrorPrompt"] = {
            {"showVersionConflict",    config.javaErrorPrompt.showVersionConflict},
            {"showMissingJava",        config.javaErrorPrompt.showMissingJava},
            {"showLoaderIncompatible", config.javaErrorPrompt.showLoaderIncompatible},
            {"showModJavaMismatch",    config.javaErrorPrompt.showModJavaMismatch}
        };

        j["javaConflictResolved"] = config.javaConflictResolved;
        j["lastLaunched"]         = config.lastLaunched;
        j["lastResult"]           = config.lastResult;

        if (!FileUtil::writeFile(path, j.dump(4, ' ', false))) {
            Logger::instance().error(kLogModule,
                "实例配置写入失败: " + path);
            return false;
        }

        Logger::instance().debug(kLogModule,
            "实例配置已保存: " + path);
        return true;
    }

}