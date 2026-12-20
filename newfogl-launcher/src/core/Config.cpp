#include "core/Config.h"

#include <fstream>
#include <filesystem>
#include <mutex>

#include <windows.h>

#include <nlohmann/json.hpp>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * Config.cpp - 全局配置读写实现
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Config";
        constexpr const char* kConfigVersion = "1.0.0";

        // 登录线程与 UI 可能同时读写配置，用递归锁支持 updateGlobal 内部再次加锁
        std::recursive_mutex g_configMutex;

        /**
         * UTF-8 路径转宽字符路径
         *
         * @param str UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         *
         * 注意事项：
         *   · std::filesystem::path 从窄字符串构造时按系统 ANSI 解释，
         *     中文目录会变成乱码导致读写失败；显式转宽字符可绕开编码推断
         */
        std::wstring utf8ToWide(const std::string& str) {
            if (str.empty()) return L"";
            const int size = MultiByteToWideChar(
                CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                                result.data(), size);
            return result;
        }

        std::string getString(const nlohmann::json& j, const char* key, const std::string& def) {
            if (!j.contains(key) || !j[key].is_string()) return def;
            return j[key].get<std::string>();
        }

        int getInt(const nlohmann::json& j, const char* key, int def) {
            if (!j.contains(key) || !j[key].is_number_integer()) return def;
            return j[key].get<int>();
        }

        bool getBool(const nlohmann::json& j, const char* key, bool def) {
            if (!j.contains(key) || !j[key].is_boolean()) return def;
            return j[key].get<bool>();
        }

    }

    GlobalConfig Config::loadGlobal(const std::string& path) {
        std::lock_guard<std::recursive_mutex> lock(g_configMutex);
        GlobalConfig cfg;

        std::ifstream file(std::filesystem::path(utf8ToWide(path)),
                           std::ios::binary | std::ios::in);
        if (!file.is_open()) {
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

        cfg.version = getString(j, "version", kConfigVersion);
        if (cfg.version.rfind("1.", 0) != 0) {
            Logger::instance().warn(kLogModule,
                "配置版本 " + cfg.version + " 非 1.x，按默认值加载");
            return cfg;
        }

        cfg.firstRunTipShown = getBool(j, "firstRunTipShown", false);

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
                acc.skinUrl      = getString(a, "skinUrl", "");
                cfg.accounts.push_back(acc);
            }
        }

        if (j.contains("offline") && j["offline"].is_object()) {
            const auto& jo = j["offline"];
            cfg.offline.username = getString(jo, "username", cfg.offline.username);
            cfg.offline.uuid     = getString(jo, "uuid", cfg.offline.uuid);
        }

        if (j.contains("java") && j["java"].is_object()) {
            const auto& jv = j["java"];
            cfg.java.jre17Path      = getString(jv, "jre17Path", "");
            cfg.java.jre21Path      = getString(jv, "jre21Path", "");
            cfg.java.gameJavaPath   = getString(jv, "gameJavaPath", "");
            cfg.java.defaultVersion = getInt(jv, "defaultVersion", 17);
        }

        if (j.contains("runtime") && j["runtime"].is_object()) {
            cfg.runtime.autoRepairOnStartup =
                getBool(j["runtime"], "autoRepairOnStartup",
                        cfg.runtime.autoRepairOnStartup);
        }

        if (j.contains("ui") && j["ui"].is_object()) {
            const auto& ju = j["ui"];
            cfg.ui.language     = getString(ju, "language", "zh-CN");
            cfg.ui.theme        = getString(ju, "theme", "dark");
            cfg.ui.windowWidth  = getInt(ju, "windowWidth", 900);
            cfg.ui.windowHeight = getInt(ju, "windowHeight", 600);
        }

        if (j.contains("download") && j["download"].is_object()) {
            const auto& jd = j["download"];
            cfg.download.mirror     = getString(jd, "mirror", "official");
            // M09-015 修复：默认值对齐文档口径（docs/01 附录 D、
            // docs/08 配置速查、docs/04 均为 4；原默认 64 与文档漂移，
            // 弱网/低配磁盘上会造成争抢）
            cfg.download.maxThreads = getInt(jd, "maxThreads", 4);
        }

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

        if (j.contains("launch") && j["launch"].is_object()) {
            const auto& jlv = j["launch"];
            cfg.launch.launcherVisibility =
                getString(jlv, "launcherVisibility", cfg.launch.launcherVisibility);
            cfg.launch.processPriority =
                getString(jlv, "processPriority", cfg.launch.processPriority);
            cfg.launch.windowSize =
                getString(jlv, "windowSize", cfg.launch.windowSize);
        }

        if (j.contains("memory") && j["memory"].is_object()) {
            const auto& jm = j["memory"];
            cfg.memory.autoMode =
                getBool(jm, "autoMode", cfg.memory.autoMode);
            cfg.memory.allocMB =
                getInt(jm, "allocMB", cfg.memory.allocMB);
            cfg.memory.optimizeBeforeLaunch =
                getBool(jm, "optimizeBeforeLaunch", cfg.memory.optimizeBeforeLaunch);
        }

        if (j.contains("advanced") && j["advanced"].is_object()) {
            const auto& ja = j["advanced"];
            cfg.advanced.gcMode =
                getString(ja, "gcMode", cfg.advanced.gcMode);
            cfg.advanced.disableLaunchWrapper =
                getBool(ja, "disableLaunchWrapper", cfg.advanced.disableLaunchWrapper);
            cfg.advanced.disableUnsafeAgent =
                getBool(ja, "disableUnsafeAgent", cfg.advanced.disableUnsafeAgent);
            cfg.advanced.highPerformanceGpu =
                getBool(ja, "highPerformanceGpu", cfg.advanced.highPerformanceGpu);
            cfg.advanced.experimentalFeatures =
                getBool(ja, "experimentalFeatures", cfg.advanced.experimentalFeatures);
        }

        if (j.contains("background") && j["background"].is_object()) {
            const auto& jb = j["background"];
            cfg.background.fitMode =
                getString(jb, "fitMode", cfg.background.fitMode);
            cfg.background.opacity =
                getInt(jb, "opacity", cfg.background.opacity);
            cfg.background.blur =
                getInt(jb, "blur", cfg.background.blur);
            cfg.background.colorOverlay =
                getBool(jb, "colorOverlay", cfg.background.colorOverlay);
            cfg.background.imageName =
                getString(jb, "imageName", cfg.background.imageName);
        }

        if (j.contains("accessibility") && j["accessibility"].is_object()) {
            cfg.accessibility.autoChinese =
                getBool(j["accessibility"], "autoChinese", cfg.accessibility.autoChinese);
        }

        Logger::instance().info(kLogModule, "配置加载成功: " + path);
        return cfg;
    }

    bool Config::hasLoggedInAccount(const GlobalConfig& config) {
        for (const auto& acc : config.accounts) {
            if (acc.type == "microsoft" && !acc.username.empty()) {
                return true;
            }
        }
        return false;
    }

    void Config::saveGlobal(const std::string& path, const GlobalConfig& config) {
        std::lock_guard<std::recursive_mutex> lock(g_configMutex);
        nlohmann::json j;

        j["version"] = config.version;
        j["firstRunTipShown"] = config.firstRunTipShown;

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
            ja["skinUrl"]      = a.skinUrl;
            j["accounts"].push_back(ja);
        }

        j["offline"] = {
            {"username", config.offline.username},
            {"uuid",     config.offline.uuid}
        };

        j["java"] = {
            {"jre17Path",      config.java.jre17Path},
            {"jre21Path",      config.java.jre21Path},
            {"gameJavaPath",   config.java.gameJavaPath},
            {"defaultVersion", config.java.defaultVersion}
        };

        j["runtime"] = {
            {"autoRepairOnStartup", config.runtime.autoRepairOnStartup}
        };

        j["ui"] = {
            {"language",     config.ui.language},
            {"theme",        config.ui.theme},
            {"windowWidth",  config.ui.windowWidth},
            {"windowHeight", config.ui.windowHeight}
        };

        j["download"] = {
            {"mirror",     config.download.mirror},
            {"maxThreads", config.download.maxThreads}
        };

        j["logging"] = {
            {"debugEnabled",  config.logging.debugEnabled},
            {"consoleFilter", config.logging.consoleFilter}
        };

        j["launch"] = {
            {"launcherVisibility", config.launch.launcherVisibility},
            {"processPriority",    config.launch.processPriority},
            {"windowSize",         config.launch.windowSize}
        };

        j["memory"] = {
            {"autoMode",             config.memory.autoMode},
            {"allocMB",              config.memory.allocMB},
            {"optimizeBeforeLaunch", config.memory.optimizeBeforeLaunch}
        };

        j["advanced"] = {
            {"gcMode",               config.advanced.gcMode},
            {"disableLaunchWrapper", config.advanced.disableLaunchWrapper},
            {"disableUnsafeAgent",   config.advanced.disableUnsafeAgent},
            {"highPerformanceGpu",   config.advanced.highPerformanceGpu},
            {"experimentalFeatures", config.advanced.experimentalFeatures}
        };

        j["background"] = {
            {"fitMode",      config.background.fitMode},
            {"opacity",      config.background.opacity},
            {"blur",         config.background.blur},
            {"colorOverlay", config.background.colorOverlay},
            {"imageName",    config.background.imageName}
        };

        j["accessibility"] = {
            {"autoChinese", config.accessibility.autoChinese}
        };

        // M09-003 修复：截断直写改为走 FileUtil::writeFile 的
        // "临时文件 + 原子替换"链路，写一半断电不再留下坏配置
        const std::string content = j.dump(4, ' ', false);
        if (!FileUtil::writeFile(path, content)) {
            Logger::instance().error(kLogModule, "全局配置保存失败: " + path);
            return;
        }

        Logger::instance().debug(kLogModule, "配置已保存: " + path);
    }

    void Config::updateGlobal(const std::string& path,
                              const std::function<void(GlobalConfig&)>& mutator) {
        // 读与写在同一把递归锁内完成，避免并发覆盖
        std::lock_guard<std::recursive_mutex> lock(g_configMutex);

        GlobalConfig cfg = loadGlobal(path);
        mutator(cfg);
        saveGlobal(path, cfg);
    }

}