#pragma once

#include <string>
#include <vector>

/**
 * MultiVersionReport.h - 多版本冲突报告解析器
 *
 * 文档依据：03 号文档 7.2 节、04 号文档 13.5 节
 *
 * 职责：
 *   · 读取加载器写出的 multi-version-report.json
 *   · 解析冲突组、候选版本、依赖方区间与推荐保留项
 *
 * 不负责：
 *   · 生成报告（由 Java 加载器的 MultiVersionReport 负责）
 *   · 改名或删除 jar（由 MainWindow 在玩家确认后执行）
 *   · 界面渲染（由 ui/MultiVersionDialog 负责）
 *
 * 依赖：
 *   · nlohmann-json - 解析 JSON
 *   · FileUtil - 读取文件
 *   · Logger - 失败时记录
 *
 * 被依赖：
 *   · app/LaunchFlow - 识别 [NEWFOG_MULTIVERSION] 后回调路径
 *   · ui/MainWindow - 读取报告并弹出选择框
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 候选版本
     */
    struct MultiVersionCandidate {
        std::string jarFile;        // jar 文件名
        std::string jarPath;        // jar 绝对路径
        std::string version;        // 版本号
        bool        recommended = false;   // 是否为推荐保留项
        bool        satisfiesAll = false;  // 是否满足全部硬依赖方
        int         satisfiedCount = 0;    // 满足的硬依赖方数量
        int         requiredCount = 0;     // 硬依赖方总数
        std::vector<std::string> unsatisfied;  // 不满足的依赖方描述
    };

    /**
     * 依赖方
     */
    struct MultiVersionDependent {
        std::string modId;          // 依赖方 modid
        std::string displayName;    // 依赖方显示名，可能为空
        std::string jarFile;        // 依赖方 jar 文件名
        std::string range;          // 声明的版本区间
        bool        mandatory = true;          // 是否硬依赖
        bool        recommendedSatisfies = true;  // 推荐版本是否满足
    };

    /**
     * 冲突组
     */
    struct MultiVersionConflict {
        std::string loader;             // FABRIC / FORGE / NEOFORGE
        std::string loaderLabel;        // 中文加载器名
        std::string modId;              // 重复的 modid
        std::string displayName;        // 显示名，可能为空
        std::string recommendedJar;     // 推荐保留的 jar 文件名
        std::string recommendationReason;  // 推荐理由
        std::vector<MultiVersionCandidate> candidates;
        std::vector<MultiVersionDependent> dependents;
    };

    /**
     * 完整报告
     */
    struct MultiVersionReport {
        int schemaVersion = 0;
        std::string instance;
        std::vector<MultiVersionConflict> conflicts;

        /**
         * 读取并解析报告
         *
         * @param filePath 报告完整路径
         * @param report   输出参数：解析结果
         * @param error    输出参数：失败原因
         * @return 解析成功且至少有一组冲突返回 true
         *
         * 注意事项：
         *   · 顶层结构损坏或没有冲突组时返回 false
         *   · 单个冲突组缺字段时尽量补默认值，不因一组损坏丢弃整份报告
         */
        static bool load(const std::string& filePath,
                         MultiVersionReport& report,
                         std::string& error);
    };

}  // namespace NewFogL
