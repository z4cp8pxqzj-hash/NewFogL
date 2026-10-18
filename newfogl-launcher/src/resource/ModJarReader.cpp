#include "ModJarReader.h"

#include <QtCore/private/qzipreader_p.h>
#include <QFileInfo>
#include <QStringList>
#include <QJsonDocument>
#include <QJsonObject>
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

    // ===== 1. Fabric =====
    const QByteArray fabricRaw = reader.fileData("fabric.mod.json");
    if (!fabricRaw.isEmpty()) {
        info.loaderName = "Fabric";
        fillFromJson(QJsonDocument::fromJson(fabricRaw).object(), info);
    }

    // ===== 2. Quilt =====
    if (info.modId.isEmpty()) {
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
    if (info.modId.isEmpty()) {
        QByteArray tomlRaw = reader.fileData("META-INF/neoforge.mods.toml");
        if (!tomlRaw.isEmpty()) {
            info.loaderName = "NeoForge";
        } else {
            tomlRaw = reader.fileData("META-INF/mods.toml");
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