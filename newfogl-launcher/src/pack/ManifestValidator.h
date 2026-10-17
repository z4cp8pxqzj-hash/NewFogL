#pragma once

#include <string>

#include "pack/PackManifest.h"

/**
 * ManifestValidator.h - manifest.json 字段校验
 *
 * 文档依据：04 号文档（启动器开发文档）9.2 节
 *
 * 职责：
 *   · 校验 formatVersion / gameVersion / loader 等关键字段
 *   · 提供详细的中文错误信息
 *
 * 不负责：
 *   · JSON 文件的解析（由 PackImporter 负责）
 *   · 文件是否存在的校验（由 PackImporter 负责）
 *
 * 依赖：
 *   · PackManifest - 数据结构
 *
 * 被依赖：
 *   · PackImporter - 导入整合包时校验
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ManifestValidator {
    public:
        /**
         * 校验整合包元数据
         *
         * 文档依据：04 号文档 9.2 节
         *
         * @param manifest 待校验的元数据
         * @param errorMsg 输出参数：校验失败时的中文原因
         * @return 校验通过返回 true；失败返回 false 并填充 errorMsg
         *
         * 注意事项：
         *   · 只校验核心字段，不校验模组列表里每个 jar 是否真的存在
         *   · 错误信息应当可以直接展示给用户
         */
        static bool validate(const PackManifest& manifest, std::string& errorMsg);
    };

}