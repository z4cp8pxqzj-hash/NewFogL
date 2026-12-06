#pragma once

#include <QString>
#include <QByteArray>

/**
 * ModJarReader.h - Mod 压缩包元数据读取
 *
 * 职责：
 *   · 读取 jar 内的加载器元数据（fabric.mod.json / quilt.mod.json /
 *     META-INF/mods.toml / META-INF/neoforge.mods.toml）
 *   · 解析出 modid、显示名、版本、简介与加载器归属
 *   · 取出图标字节（元数据声明的 icon / logoFile，或 assets/<modid>/ 下的 png）
 *
 * 不负责：
 *   · 依赖解析与静态预检（由 Java 加载器负责）
 *   · 把字节转成 QPixmap（属于 UI 层的事）
 *   · 写盘（图标字节只在内存中传递）
 *
 * 依赖：
 *   · QZipReader（QtCore 私有 API） - 读取 zip 条目
 *   · QJsonDocument / QRegularExpression - 解析 JSON 与 TOML
 *
 * 被依赖：
 *   · ModManagePage - 列表显示名与图标的来源
 *
 * 说明：
 *   · 读不到元数据不算异常，调用方回退到文件名即可
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class ModJarReader {
    public:
        /**
         * 读取结果
         */
        struct ModInfo {
            bool         ok = false;   // 是否成功拿到 modid
            QString      modId;        // 模组唯一标识
            QString      name;         // 显示名，可能为空
            QString      version;      // 版本号，可能为空
            QString      description;  // 简介，可能为空
            QString      loaderName;   // 加载器归属：Fabric / Quilt / Forge / NeoForge
            bool         hasFabricManifest = false; // 是否存在 fabric.mod.json
            bool         hasForgeManifest  = false; // 是否存在 META-INF/mods.toml
            bool         hasNeoManifest    = false; // 是否存在 META-INF/neoforge.mods.toml
            QString      iconEntry;    // 图标在压缩包内的路径，可能为空
            QByteArray   iconData;     // 图标原始字节，可能为空
            QString      error;        // 失败原因，成功时为空
        };

        /**
         * 读取一个 Mod 压缩包
         *
         * @param jarPath 压缩包完整路径
         * @return 元数据；无法识别时 ok 为 false，调用方应回退到文件名
         */
        static ModInfo read(const QString& jarPath);
    };

}
