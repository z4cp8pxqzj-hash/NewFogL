#include "core/Config.h"

#include <fstream>

#include "core/Logger.h"

/**
 * Config.cpp - 全局配置读写实现
 *
 * 文档依据：04 号文档（启动器开发文档）5.3 节
 *
 * 职责：
 *   · 用 nlohmann-json 解析 / 序列化 NewFogL-config.json
 *   · 字段缺失时用默认值补全
 *   · 失败时记日志，不抛异常
 *
 * 不负责：
 *   · 配置版本迁移（08 补充文档 9.2 节，暂未实现）
 *
 * 依赖：
 *   · Config.h
 *   · Logger
 *   · nlohmann-json
 *   · <fstream>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 日志模块名，对齐 04 号文档 15.1 节
        constexpr const char* kLogModule = "Config";

        // 配置文件格式版本
        // 文档依据：08 补充文档 9.1 节
        constexpr const char* kConfigVersion = "1.0.0";

        /**
         * 从 JSON 对象安全取字符串，缺失时返回默认值
         *
         * @param j   JSON 对象
         * @param key 字段名
         * @param def 默认值
         * @return 字段值或默认值
         */
        std::string getString(const nlohmann::json& j,
                              const char* key,
                              const std::string& def) {
            if (!j.contains(key) || !j[key].is_string()) return def;
            return j[key].get<std::string>();
        }

        /**
         * 从 JSON 对象安全取整数，缺失时返回默认值
         *
         * @param j   JSON 对象
         * @param key 字段名
         * @param def 默认值
         * @return 字段值或默认值
         */
        int getInt(const nlohmann::json& j, const char* key, int def) {
            if (!j.contains(key) || !j[key].is_number_integer()) return def;
            return j[key].get<int>();
        }

        /**
         * 从 JSON 对象安全取布尔，缺失时返回默认值
         *
         * @param j   JSON 对象
         * @param key 字段名
         * @param def 默认值
         * @return 字段值或默认值
         */
        bool getBool(const nlohmann::json& j, const char* key, bool def) {
            if (!j.contains(key) || !j[key].is_boolean()) return def;
            return j[key].get<bool>();
        }

    }

    GlobalConfig Config::loadGlobal(const std::string& path) {
        GlobalConfig cfg;

        std::ifstream file(path, std::ios::binary | std::ios::in);
        if (!file.is_open()) {
            // 文件不存在 → 返回默认配置，记 WARN
            // 文档依据：08 补充文档 9.3 节
            Logger::instance().warn(kLogModule,
                "配置文件不存在，使用默认配置: " + path);
            return cfg;
        }

        nlohmann::json j;
        try {
            file >> j;
        } catch (const std::exception& e) {
            Logger::instance().error(kLogModule,
                std::string("配置文件解析失败，使用默认配置: ") + e.what());
            return cfg;
        }

        // ---- 版本校验 ----
        // 文档依据：08 补充文档 9.2 节
        cfg.version = getString(j, "version", kConfigVersion);
        if (cfg.version.rfind("1.", 0) != 0) {
            Logger::instance().warn(kLogModule,
                "配置版本 " + cfg.version + " 非 1.x，按默认值加载");
            return cfg;
        }

        // ---- accounts ----
        if (j.contains("accounts") && j["accounts"].is_array()) {
            for (const auto& a : j["accounts"]) {
                Account acc;
                acc.id           = getString(a, "id", "");
                acc.type         = getString(a, "type", "offline");
                acc.username     = getString(a, "username", "");
                acc.uuid         = getString(a, "uuid", "");
                acc.accessToken  = getString(a, "accessToken", "");
                acc.refreshToken = getString(a, "refreshToken", "");
                acc.expiresAt    = getString(a, "expiresAt", "");
                acc.isDefault    = getBool(a, "isDefault", false);
                cfg.accounts.push_back(acc);
            }
        }

        // ---- java ----
        if (j.contains("java") && j["java"].is_object()) {
            const auto& jv = j["java"];
            cfg.java.jre17Path      = getString(jv, "jre17Path", "");
            cfg.java.jre21Path      = getString(jv, "jre21Path", "");
            cfg.java.defaultVersion = getInt(jv, "defaultVersion", 17);
        }

        // ---- ui ----
        if (j.contains("ui") && j["ui"].is_object()) {
            const auto& ju = j["ui"];
            cfg.ui.language     = getString(ju, "language", "zh-CN");
            cfg.ui.theme        = getString(ju, "theme", "dark");
            cfg.ui.windowWidth  = getInt(ju, "windowWidth", 900);
            cfg.ui.windowHeight = getInt(ju, "windowHeight", 600);
        }

        // ---- download ----
        if (j.contains("download") && j["download"].is_object()) {
            const auto& jd = j["download"];
            cfg.download.mirror     = getString(jd, "mirror", "official");
            cfg.download.maxThreads = getInt(jd, "maxThreads", 4);
        }

        // ---- logging ----
        if (j.contains("logging") && j["logging"].is_object()) {
            const auto& jl = j["logging"];
            cfg.logging.debugEnabled = getBool(jl, "debugEnabled", true);
            if (jl.contains("consoleFilter") && jl["consoleFilter"].is_array()) {
                for (const auto& m : jl["consoleFilter"]) {
                    if (m.is_string()) {
                        cfg.logging.consoleFilter.push_back(m.get<std::string>());
                    }
                }
            }
        }

        Logger::instance().info(kLogModule,
            "配置加载成功: " + path);
        return cfg;
    }

    void Config::saveGlobal(const std::string& path,
                            const GlobalConfig& config) {
        nlohmann::json j;

        j["version"] = config.version;

        // ---- accounts ----
        j["accounts"] = nlohmann::json::array();
        for (const auto& a : config.accounts) {
            nlohmann::json ja;
            ja["id"]           = a.id;
            ja["type"]         = a.type;
            ja["username"]     = a.username;
            ja["uuid"]         = a.uuid;
            ja["accessToken"]  = a.accessToken;
            ja["refreshToken"] = a.refreshToken;
            ja["expiresAt"]    = a.expiresAt;
            ja["isDefault"]    = a.isDefault;
            j["accounts"].push_back(ja);
        }

        // ---- java ----
        j["java"] = {
            {"jre17Path",      config.java.jre17Path},
            {"jre21Path",      config.java.jre21Path},
            {"defaultVersion", config.java.defaultVersion}
        };

        // ---- ui ----
        j["ui"] = {
            {"language",     config.ui.language},
            {"theme",        config.ui.theme},
            {"windowWidth",  config.ui.windowWidth},
            {"windowHeight", config.ui.windowHeight}
        };

        // ---- download ----
        j["download"] = {
            {"mirror",     config.download.mirror},
            {"maxThreads", config.download.maxThreads}
        };

        // ---- logging ----
        j["logging"] = {
            {"debugEnabled",  config.logging.debugEnabled},
            {"consoleFilter", config.logging.consoleFilter}
        };

        // ---- 写入文件（UTF-8 无 BOM，缩进 4 空格）----
        std::ofstream file(path,
            std::ios::binary | std::ios::out | std::ios::trunc);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule,
                "无法打开配置文件写入: " + path);
            return;
        }

        // dump(4) = 缩进 4 空格；ensure_ascii=false 保留中文
        file << j.dump(4, ' ', false);
        if (!file.good()) {
            Logger::instance().error(kLogModule,
                "写入配置文件失败: " + path);
            return;
        }

        Logger::instance().debug(kLogModule,
            "配置已保存: " + path);
    }

}