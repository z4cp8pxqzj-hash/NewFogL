#pragma once

#include <string>
#include <vector>

/**
 * Config.h - 全局配置读写
 *
 * 文档依据：04 号文档（启动器开发文档）5.3 节
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    struct JavaConfig {
        std::string jre17Path;
        std::string jre21Path;
        int         defaultVersion = 17;
    };

    struct UiConfig {
        std::string language     = "zh-CN";
        std::string theme        = "dark";
        int         windowWidth  = 900;
        int         windowHeight = 600;
    };

    struct DownloadConfig {
        std::string mirror     = "official";
        int         maxThreads = 4;
    };

    struct LoggingConfig {
        bool                     debugEnabled  = true;
        std::vector<std::string> consoleFilter;
    };

    struct Account {
        std::string id;
        std::string type;
        std::string username;
        std::string uuid;
        std::string accessToken;
        std::string refreshToken;
        std::string expiresAt;
        bool        isDefault = false;
    };

    struct GlobalConfig {
        std::string              version = "1.0.0";
        std::vector<Account>     accounts;
        JavaConfig               java;
        UiConfig                 ui;
        DownloadConfig           download;
        LoggingConfig            logging;
    };

    class Config {
    public:
        static GlobalConfig loadGlobal(const std::string& path);
        static void saveGlobal(const std::string& path,
                               const GlobalConfig& config);
    };

}