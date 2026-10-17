#pragma once

#include <string>
#include <vector>

/**
 * PackManifest.h - .nfp 整合包元数据结构
 *
 * 文档依据：04 号文档（启动器开发文档）9.1 节
 *          01 架构文档 5.4 节
 *
 * 职责：
 *   · 定义 manifest.json 的内存结构
 *   · 作为导出 / 导入流程的数据载体
 *
 * 不负责：
 *   · 读写文件（由 PackExporter / PackImporter 负责）
 *   · 字段校验（由 ManifestValidator 负责）
 *
 * 依赖：
 *   · 无（纯数据结构）
 *
 * 被依赖：
 *   · ManifestValidator - 校验字段合法性
 *   · PackExporter - 打包时填充
 *   · PackImporter - 解包时读取
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 单个模组条目
     *
     * 文档依据：04 号文档 9.1 节
     */
    struct ModEntry {
        std::string file;       // 相对路径，如 "mods/F001_jei.jar"
        std::string modId;      // modid，如 "jei"
        std::string version;    // 版本，如 "15.2.0"
    };

    /**
     * 包含内容开关
     *
     * 文档依据：04 号文档 9.1 节、01 架构文档 5.4 节
     *
     * 模组（mods）始终包含，不在本结构内。
     */
    struct PackIncludes {
        bool saves         = false;
        bool resourcepacks = false;
        bool shaderpacks   = false;
        bool screenshots   = false;
        bool servers       = false;
        bool options       = false;
        bool skins         = false;
    };

    /**
     * 整合包元数据
     *
     * 文档依据：04 号文档 9.1 节
     *
     * 字段定义完全按 01 架构文档 5.4 节，不增不减。
     */
    struct PackManifest {
        int         formatVersion = 1;
        std::string packName;
        std::string packVersion;
        std::string author;
        std::string description;
        std::string createdAt;      // ISO 8601

        std::string gameVersion;    // 固定 "1.20.1"
        std::string loader;         // forge / neoforge / fabric
        std::string loaderVersion;
        int         javaVersion = 17;
        std::string recommendedMemory;
        std::string minMemory;

        int                  modCount = 0;
        std::vector<ModEntry> mods;

        PackIncludes includes;

        std::string checksum;
    };

}