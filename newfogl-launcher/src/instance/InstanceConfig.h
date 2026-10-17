#pragma once

#include <string>
#include <vector>

/**
 * InstanceConfig.h - 实例配置数据结构与读写
 *
 * 文档依据：04 号文档（启动器开发文档）12.1 节
 *          08 补充文档 3.3 节
 *
 * 职责：
 *   · 定义 instance.json 的数据结构
 *   · 从文件读取实例配置（缺字段用默认值补全）
 *   · 把实例配置写回文件（UTF-8 无 BOM）
 *
 * 不负责：
 *   · 实例列表扫描 / 增删改（由 InstanceManager 负责）
 *   · 实例目录结构创建（由 InstanceManager 负责）
 *   · 全局配置读写（由 core/Config 负责）
 *
 * 依赖：
 *   · nlohmann-json - JSON 解析 / 序列化
 *   · FileUtil - 读写文件
 *   · Logger - 失败时记录
 *
 * 被依赖：
 *   · InstanceManager - 加载 / 保存实例
 *   · main 流程 - 读取实例配置
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * Java 冲突提示开关
     *
     * 文档依据：08 补充文档 3.4 节
     *
     * 全部默认 true，用户可在实例设置里逐项关闭。
     */
    struct JavaErrorPrompt {
        bool showVersionConflict     = true;
        bool showMissingJava         = true;
        bool showLoaderIncompatible  = true;
        bool showModJavaMismatch     = true;
    };

    /**
     * 实例配置
     *
     * 文档依据：04 号文档 12.1 节
     *
     * 字段定义完全按 08 补充文档 3.3 节，不增不减。
     */
    struct InstanceConfig {
        std::string instanceName;
        std::string gameVersion     = "1.20.1";
        std::string loader;                         // forge / neoforge / fabric
        std::string loaderVersion;
        int         javaVersion     = 17;
        std::string javaPath;
        std::string maxMemory       = "4G";
        std::string minMemory       = "2G";
        std::vector<std::string> jvmArgs;
        JavaErrorPrompt javaErrorPrompt;
        bool        javaConflictResolved = false;
        std::string lastLaunched;                   // ISO 8601
        std::string lastResult;                     // success / crash
    };

    /**
     * 实例配置读写
     *
     * 文档依据：04 号文档 12.1 节
     */
    class InstanceConfigIO {
    public:
        /**
         * 从文件读取实例配置
         *
         * 文档依据：08 补充文档 3.3 节、9.3 节
         *
         * @param path 文件路径
         * @return 解析后的配置；文件不存在或解析失败时返回默认配置
         *
         * 注意事项：
         *   · 缺失字段用结构体默认值补全，不抛异常
         *   · 失败时记 WARN，调用方可直接使用返回值
         */
        static InstanceConfig load(const std::string& path);

        /**
         * 把实例配置写入文件
         *
         * 文档依据：08 补充文档 3.3 节
         *
         * @param path   目标文件路径
         * @param config 要写入的配置
         * @return 成功返回 true；失败返回 false 并记 ERROR 日志
         *
         * 注意事项：
         *   · 以 UTF-8 无 BOM 写入，缩进 4 空格
         *   · 不自动创建父目录（由调用方保证）
         */
        static bool save(const std::string& path, const InstanceConfig& config);
    };

}