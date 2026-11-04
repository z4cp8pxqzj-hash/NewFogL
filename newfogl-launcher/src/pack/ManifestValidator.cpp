#include "pack/ManifestValidator.h"

/**
 * ManifestValidator.cpp - manifest.json 字段校验实现
 *
 * 文档依据：04 号文档（启动器开发文档）9.2 节
 *
 * 职责：
 *   · 逐项校验字段，遇到错误就停止并返回原因
 *
 * 依赖：
 *   · ManifestValidator.h
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    bool ManifestValidator::validate(const PackManifest& manifest,
                                     std::string& errorMsg) {
        errorMsg.clear();

        // 1. 校验 formatVersion
        // 文档依据：04 号文档 9.2 节
        if (manifest.formatVersion != 1) {
            errorMsg = "整合包版本过新，请升级 NewFogL（当前支持版本：1）";
            return false;
        }

        // 2. 校验 gameVersion
        if (manifest.gameVersion != "1.20.1") {
            errorMsg = "只支持 1.20.1 整合包（当前包版本：" 
                     + manifest.gameVersion + "）";
            return false;
        }

        // 3. 校验 loader
        // mixed 表示三家共存包（NewFogL 自己导出的包一律是 mixed）；
        // 单加载器包（外部整合包）仍然接受三家之一
        if (manifest.loader != "mixed" &&
            manifest.loader != "forge" &&
            manifest.loader != "neoforge" &&
            manifest.loader != "fabric") {
            errorMsg = "不支持的加载器：" + manifest.loader;
            return false;
        }

        // 4. 校验 modCount 与 mods 列表长度是否一致
        if (manifest.modCount != static_cast<int>(manifest.mods.size())) {
            errorMsg = "元数据损坏：modCount (" 
                     + std::to_string(manifest.modCount) 
                     + ") 与实际模组数量 (" 
                     + std::to_string(manifest.mods.size()) + ") 不符";
            return false;
        }

        return true;
    }

}