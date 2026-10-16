#pragma once

#include <string>
#include <vector>

#include <nlohmann/json.hpp>

/**
 * Config.h - 全局配置读写
 *
 * 文档依据：04 号文档（启动器开发文档）5.3 节
 *          08 补充文档（配置文件速查）第二部分
 *
 * 职责：
 *   · 定义 NewFogL-config.json 的数据结构
 *   · 从文件读取配置（缺字段用默认值补全）
 *   · 把配置写回文件（UTF-8 无 BOM）
 *
 * 不负责：
 *   · 配置字段的具体用途（由各业务模块自行读取）
 *   · 实例配置 instance.json（由 InstanceConfig 负责）
 *   · 配置文件路径推导（由 PathResolver::getConfigPath 负责）
 *
 * 依赖：
 *   · nlohmann-json - JSON 解析 / 序列化
 *   · Logger - 失败时记录
 *   · PathResolver - 调用方负责传入路径
 *
 * 被依赖：
 *   · main.cpp - 启动时加载全局配置
 *   · 所有需要读配置的模块
 *
 * 说明：
 *   · loadGlobal 在文件不存在或解析失败时返回默认配置并记 WARN，
 *     不抛异常，调用方可无脑使用返回值
 *   · saveGlobal 失败时只记 ERROR 日志，不回滚
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    // ============ Java 配置 ============

    /**
     * Java 运行时配置
     *
     * 文档依据：08 补充文档 2.3 节
     *
     * 字段完全按文档定义，不增不减。
     */
    struct JavaConfig {
        std::string jre17Path;
        std::string jre21Path;
        int         defaultVersion = 17;
    };

    // ============ UI 配置 ============

    /**
     * UI 界面配置
     *
     * 文档依据：08 补充文档 2.3 节
     */
    struct UiConfig {
        std::string language     = "zh-CN";
        std::string theme        = "dark";
        int         windowWidth  = 900;
        int         windowHeight = 600;
    };

    // ============ 下载配置 ============

    /**
     * 下载相关配置
     *
     * 文档依据：08 补充文档 2.3 节
     */
    struct DownloadConfig {
        std::string mirror     = "official";
        int         maxThreads = 4;
    };

    // ============ 日志配置 ============

    /**
     * 日志配置
     *
     * 文档依据：08 补充文档 2.3 节
     */
    struct LoggingConfig {
        bool                     debugEnabled  = true;
        std::vector<std::string> consoleFilter;
    };

    // ============ 账号 ============

    /**
     * 单个账号
     *
     * 文档依据：08 补充文档 2.3 节
     */
    struct Account {
        std::string id;
        std::string type;         // microsoft / offline
        std::string username;
        std::string uuid;
        std::string accessToken;  // 可空
        std::string refreshToken; // 可空
        std::string expiresAt;    // 可空
        bool        isDefault = false;
    };

    // ============ 全局配置 ============

    /**
     * 全局配置根对象
     *
     * 文档依据：08 补充文档 2.3 节
     */
    struct GlobalConfig {
        std::string              version = "1.0.0";
        std::vector<Account>     accounts;
        JavaConfig               java;
        UiConfig                 ui;
        DownloadConfig           download;
        LoggingConfig            logging;
    };

    // ============ 读写接口 ============

    /**
     * 配置读写工具
     *
     * 文档依据：04 号文档 5.3 节
     */
    class Config {
    public:
        /**
         * 从文件读取全局配置
         *
         * 文档依据：04 号文档 5.3 节、08 补充文档 9.3 节
         *
         * @param path 配置文件路径
         * @return 解析后的配置；文件不存在或解析失败时返回默认配置
         *
         * 注意事项：
         *   · 缺失字段用结构体默认值补全，不抛异常
         *   · 主版本号不是 "1." 时记 WARN，但依然返回默认配置
         */
        static GlobalConfig loadGlobal(const std::string& path);

        /**
         * 把全局配置写入文件
         *
         * 文档依据：04 号文档 5.3 节
         *
         * @param path   目标文件路径
         * @param config 要写入的配置
         *
         * 注意事项：
         *   · 以 UTF-8 无 BOM 写入
         *   · 缩进 4 空格，保持可读
         *   · 失败时记 ERROR 日志，不抛异常
         */
        static void saveGlobal(const std::string& path,
                               const GlobalConfig& config);
    };

}
