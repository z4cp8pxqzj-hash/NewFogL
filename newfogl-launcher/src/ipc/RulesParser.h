#pragma once

#include <string>

/**
 * RulesParser.h - 启动计划（newfog-rules.json）解析器
 *
 * 文档依据：02 号接口文档 5.1 ~ 5.4 节
 *
 * 职责：
 *   · 读取 newfog-rules.json
 *   · 提取 scriptPath / javaPath / gameVersion 等关键字段
 *   · 统计沙盒数量 / 加载顺序数量供 UI 展示
 *
 * 不负责：
 *   · 解析 sandboxes 里的 classLoaderName / sharedLibs（启动器不关心）
 *   · 校验 shortIdMap 的一致性
 *
 * 依赖：
 *   · nlohmann-json - 解析 JSON
 *   · FileUtil - 读取文件
 *   · Logger - 失败时记录
 *
 * 被依赖：
 *   · main 流程 - [STATE] PLAN_READY 后调用
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 提取出的启动计划核心数据
     *
     * 文档依据：02 号接口文档 5.4 节
     */
    struct LoadRules {
        std::string instanceName;
        std::string gameVersion;
        std::string loader;
        std::string loaderVersion;
        int         javaVersion = 17;
        std::string javaPath;
        std::string scriptPath;

        // 以下仅用于日志展示，不参与启动逻辑
        int sandboxCount    = 0;
        int loadOrderCount  = 0;
        int cycleGroupCount = 0;
    };

    class RulesParser {
    public:
        /**
         * 解析 newfog-rules.json
         *
         * 文档依据：02 号接口文档 5.1 ~ 5.4 节
         *
         * @param filePath 文件完整路径（通常在 cache\{instanceName}\ 下）
         * @param rules    输出参数：解析后的核心数据结构
         * @return 解析成功且必填字段（scriptPath / gameVersion）合法返回 true
         *
         * 注意事项：
         *   · 缺失的非核心字段用默认值补全
         *   · 文件不存在或 JSON 损坏返回 false
         *   · 校验 gameVersion 必须为 "1.20.1"
         */
        static bool load(const std::string& filePath, LoadRules& rules);
    };

}