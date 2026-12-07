#include "core/RuntimeCatalog.h"

#include <fstream>
#include <nlohmann/json.hpp>

/**
 * RuntimeCatalog.cpp - 运行时版本清单读取实现
 *
 * 文档依据：04 号文档 13 节、11 号文档 11.1 节（失败必须计数并给出原因）
 *
 * 职责：
 *   · 读 newfogl-runtime.json，字段缺失时逐项回退默认值
 *   · 结构版本不认识或文件坏时，整体回退并记录原因
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

RuntimeCatalog RuntimeCatalog::load(const std::string& mcDir) {
    RuntimeCatalog catalog;
    if (mcDir.empty()) {
        catalog.note = "mcDir 为空";
        return catalog;
    }

    // 命名刻意避开 "config"：Windows 大小写不敏感，防止与全局配置
    // NewFogL-config.json 构成同目录碰撞
    const std::string path = mcDir + "\\NewFogL\\newfogl-runtime.json";
    std::ifstream input(path, std::ios::binary);
    if (!input) {
        catalog.note = "配置文件不存在: " + path;
        return catalog;
    }

    try {
        nlohmann::json root;
        input >> root;

        const int schema = root.value("schemaVersion", 1);
        if (schema != 1) {
            catalog.note = "不支持的 schemaVersion: " + std::to_string(schema);
            return catalog;
        }

        catalog.gameVersion = root.value("gameVersion", catalog.gameVersion);
        catalog.loaderJava = root.value("loaderJava", catalog.loaderJava);
        catalog.gameJava = root.value("gameJava", catalog.gameJava);
        catalog.installerJava = root.value("installerJava", catalog.installerJava);
        catalog.forgeVersion = root.value("forgeVersion", catalog.forgeVersion);
        catalog.neoforgeVersion = root.value("neoforgeVersion", catalog.neoforgeVersion);
        catalog.fabricVersion = root.value("fabricVersion", catalog.fabricVersion);
        catalog.loaded = true;
        return catalog;
    } catch (const std::exception& e) {
        catalog.note = std::string("配置读取失败: ") + e.what();
        return catalog;
    }
}

std::string RuntimeCatalog::summary() const {
    std::string text = gameVersion + " / Java " + std::to_string(loaderJava)
            + '+' + std::to_string(gameJava) + '+' + std::to_string(installerJava)
            + " / forge " + forgeVersion
            + " / neoforge " + neoforgeVersion
            + " / fabric " + fabricVersion;
    if (!loaded) {
        text += "（默认值：" + note + "）";
    }
    return text;
}

}
