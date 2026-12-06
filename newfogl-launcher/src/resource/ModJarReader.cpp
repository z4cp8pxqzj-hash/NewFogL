#include "ModJarReader.h"

#include <QtCore/private/qzipreader_p.h>
#include <QFileInfo>
#include <QStringList>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonArray>
#include <QJsonValue>
#include <QRegularExpression>

namespace NewFogL {

namespace {

/**
 * 从 Fabric / Quilt 的 icon 字段取图标路径
 *
 * 该字段既可能是字符串，也可能是 {"128": "路径", "64": "路径"} 这样的映射，
 * 映射时取键最大（分辨率最高）的那一项
 *
 * @param icon icon 字段的值
 * @return 图标在压缩包内的路径；取不到返回空字符串
 */
QString pickIconPath(const QJsonValue& icon) {
    if (icon.isString()) return icon.toString();

    if (icon.isObject()) {
        const QJsonObject map = icon.toObject();
        int bestKey = -1;
        QString bestPath;
        for (auto it = map.begin(); it != map.end(); ++it) {
            bool isNumber = false;
            const int key = it.key().toInt(&isNumber);
            if (!isNumber) continue;
            if (key > bestKey) {
                bestKey = key;
                bestPath = it.value().toString();
            }
        }
        return bestPath;
    }
    return QString();
}

/**
 * 从 TOML 文本里抓取某个键的字符串值
 *
 * @param text TOML 全文
 * @param key  键名
 * @return 值；不存在返回空字符串
 */
QString grabTomlString(const QString& text, const QString& key) {
    const QRegularExpression re(QString("%1\\s*=\\s*\"([^\"]*)\"").arg(key));
    const auto match = re.match(text);
    return match.hasMatch() ? match.captured(1) : QString();
}

/**
 * 从 TOML 文本里抓取可能为多行的 description
 *
 * @param text TOML 全文
 * @return 简介；不存在返回空字符串
 */
QString grabTomlDescription(const QString& text) {
    const QRegularExpression reMulti("description\\s*=\\s*\"\"\"([\\s\\S]*?)\"\"\"");
    const auto matchMulti = reMulti.match(text);
    if (matchMulti.hasMatch()) return matchMulti.captured(1).trimmed();
    return grabTomlString(text, "description");
}

/**
 * 把 JSON 对象里的元数据写入结果
 *
 * @param obj  已解析的 JSON 对象
 * @param info 待填充的结果
 */
void fillFromJson(const QJsonObject& obj, ModJarReader::ModInfo& info) {
    info.modId       = obj.value("id").toString();
    info.name        = obj.value("name").toString();
    info.version     = obj.value("version").toString();
    info.description = obj.value("description").toString();
    info.iconEntry   = pickIconPath(obj.value("icon"));
}

/**
 * 文件名里的加载器标注
 *
 * Forge 构建常用 -forge / _FORGE，Fabric 构建用 -fabric。
 * 多套清单同时存在时，这是最直接的构建目标。
 */
enum class FilePreference { None, Fabric, Forge, NeoForge };

FilePreference fileNamePreference(const QString& jarPath,
                                  bool hasFabric, bool hasForge, bool hasNeo) {
    const QString lower = QFileInfo(jarPath).fileName().toLower();

    if (lower.contains("neoforge") && hasNeo) return FilePreference::NeoForge;
    if (lower.contains("forge") && !lower.contains("fabric") && hasForge) {
        return FilePreference::Forge;
    }
    if (lower.contains("fabric") && !lower.contains("forge") && hasFabric) {
        return FilePreference::Fabric;
    }
    return FilePreference::None;
}

/**
 * 判断 fabric.mod.json 的入口类是否真的在包里
 *
 * 有些 Forge 包也附带一份 fabric.mod.json，入口类却不在包里；
 * 只看清单会把它们错误地归到 Fabric。
 */
bool hasUsableFabricEntrypoint(const QJsonObject& root, QZipReader& reader) {
    const QJsonObject entrypoints = root.value("entrypoints").toObject();
    bool found = false;
    for (const char* group : {"main", "client", "preLaunch"}) {
        const QJsonArray list = entrypoints.value(group).toArray();
        for (const QJsonValue& item : list) {
            QString className;
            if (item.isString()) {
                className = item.toString();
            } else {
                className = item.toObject().value("value").toString();
            }
            if (className.isEmpty()) continue;

            const int methodSep = className.indexOf("::");
            if (methodSep > 0) className = className.left(methodSep);

            QString path = className;
            path.replace('.', '/');
            // 声明了入口却缺类，说明这套 Fabric 清单不是这个包的构建目标
            if (reader.fileData(path + ".class").isEmpty()) {
                return false;
            }
            found = true;
        }
    }
    return found;
}

} // namespace

ModJarReader::ModInfo ModJarReader::read(const QString& jarPath) {
    ModInfo info;

    if (!QFileInfo::exists(jarPath)) {
        info.error = "文件不存在";
        return info;
    }

    QZipReader reader(jarPath);
    if (!reader.isReadable()) {
        info.error = "不是可读取的压缩包";
        return info;
    }

    // ===== 1. 先判定 Fabric 清单是否真的可用 =====
    const QByteArray fabricRaw = reader.fileData("fabric.mod.json");
    const QByteArray neoToml  = reader.fileData("META-INF/neoforge.mods.toml");
    const QByteArray forgeToml = reader.fileData("META-INF/mods.toml");
    const bool hasFabric = !fabricRaw.isEmpty();
    const bool hasNeo    = !neoToml.isEmpty();
    const bool hasForge  = !forgeToml.isEmpty();
    info.hasFabricManifest = hasFabric;
    info.hasForgeManifest  = hasForge;
    info.hasNeoManifest    = hasNeo;

    bool useFabric = false;
    if (hasFabric) {
        const QJsonObject fabricRoot = QJsonDocument::fromJson(fabricRaw).object();
        const FilePreference preference =
            fileNamePreference(jarPath, hasFabric, hasForge, hasNeo);

        if (preference == FilePreference::Forge
                || preference == FilePreference::NeoForge) {
            useFabric = false;
        } else if (preference == FilePreference::Fabric) {
            useFabric = hasUsableFabricEntrypoint(fabricRoot, reader);
        } else if (hasForge || hasNeo) {
            useFabric = hasUsableFabricEntrypoint(fabricRoot, reader);
        } else {
            useFabric = true;
        }

        if (useFabric) {
            info.loaderName = "Fabric";
            fillFromJson(fabricRoot, info);
        }
    }

    // ===== 2. Quilt（只在没有 Forge 清单时考虑） =====
    if (info.modId.isEmpty() && !hasForge && !hasNeo) {
        const QByteArray quiltRaw = reader.fileData("quilt.mod.json");
        if (!quiltRaw.isEmpty()) {
            info.loaderName = "Quilt";
            const QJsonObject root   = QJsonDocument::fromJson(quiltRaw).object();
            const QJsonObject loader = root.value("quilt_loader").toObject();

            info.modId   = loader.value("id").toString();
            info.version = loader.value("version").toString();

            const QJsonObject meta = loader.value("metadata").toObject();
            info.name = meta.value("name").toString();
            if (info.name.isEmpty()) info.name = info.modId;
            info.description = meta.value("description").toString();
            info.iconEntry   = pickIconPath(meta.value("icon"));
        }
    }

    // ===== 3. NeoForge / Forge（同为 TOML，键名一致） =====
    if (info.modId.isEmpty() && (hasNeo || hasForge)) {
        QByteArray tomlRaw = neoToml;
        if (!tomlRaw.isEmpty()) {
            info.loaderName = "NeoForge";
        } else {
            tomlRaw = forgeToml;
            if (!tomlRaw.isEmpty()) info.loaderName = "Forge";
        }

        if (!tomlRaw.isEmpty()) {
            const QString text = QString::fromUtf8(tomlRaw);
            info.modId       = grabTomlString(text, "modId");
            info.name        = grabTomlString(text, "displayName");
            info.version     = grabTomlString(text, "version");
            info.iconEntry   = grabTomlString(text, "logoFile");
            info.description = grabTomlDescription(text);
        }
    }

    // ===== 4. 取图标字节：优先元数据声明的路径 =====
    if (!info.iconEntry.isEmpty()) {
        info.iconData = reader.fileData(info.iconEntry);
    }

    // 声明路径失效时，退而在 assets/<modid>/ 下找一个 png
    if (info.iconData.isEmpty() && !info.modId.isEmpty()) {
        const QString prefix = QString("assets/%1/").arg(info.modId);
        QString fallback;
        const QList<QZipReader::FileInfo> entries = reader.fileInfoList();
        for (const QZipReader::FileInfo& entry : entries) {
            if (entry.isDir) continue;
            if (!entry.filePath.endsWith(".png", Qt::CaseInsensitive)) continue;
            if (!entry.filePath.startsWith(prefix, Qt::CaseInsensitive)) continue;

            // 优先 icon.png，其次记录遇到的第一个 png
            if (entry.filePath.endsWith("/icon.png", Qt::CaseInsensitive)) {
                fallback = entry.filePath;
                break;
            }
            if (fallback.isEmpty()) fallback = entry.filePath;
        }
        if (!fallback.isEmpty()) info.iconData = reader.fileData(fallback);
    }

    if (info.modId.isEmpty()) {
        info.error = "未找到可识别的加载器元数据";
        return info;
    }

    if (info.name.isEmpty()) info.name = info.modId;
    info.ok = true;
    return info;
}

}