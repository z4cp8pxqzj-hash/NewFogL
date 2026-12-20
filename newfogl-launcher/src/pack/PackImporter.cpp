#include "pack/PackImporter.h"

#include <windows.h>
#include <nlohmann/json.hpp>

#include <cstdio>
#include <vector>

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QHash>
#include <QRegularExpression>
#include <QSettings>
#include <QString>
#include <QStringList>
#include <QtCore/private/qzipreader_p.h>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "instance/InstanceConfig.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "pack/ManifestValidator.h"
#include "pack/PackManifest.h"
#include "pack/PendingMod.h"
#include "process/ProcessLauncher.h"

/**
 * PackImporter.cpp - 整合包导入实现
 *
 * 文档依据：04 号文档（启动器开发文档）9.4 节
 *
 * 职责：
 *   · 识别包类型并确定包根前缀
 *   · 校验整合包声明的 Minecraft 版本
 *   · 把覆写文件归一化到临时 norm 目录
 *   · 按实例落点规则搬运，最后同步 Junction
 *
 * 依赖：
 *   · PathResolver / FileUtil / InstanceManager / JunctionSync
 *   · PendingMod / QZipReader / ProcessLauncher（tar.exe）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

namespace {

constexpr const char* kLogModule = "Pack";

/** 当前启动器唯一支持的 Minecraft 版本 */
constexpr const char* kSupportedGameVersion = "1.20.1";

/** 包内元数据文件，整体搬运时要跳过 */
const char* const kMetaFiles[] = {
    "manifest.json", "modrinth.index.json", "modpack.json",
    "mmc-pack.json", "mcbbs.packmeta", "instance.cfg",
    "modpack.zip", "modpack.mrpack"
};

/**
 * 探测结果
 */
struct Probe {
    PackKind kind = PackKind::Unknown;
    QString  basePrefix;        // 包内根前缀，"" 或 "pack/"
    QString  packName;
    std::string gameVersion;    // 故意不设默认值，缺失时要能被发现
    std::string loader;
    std::string loaderVersion;
    std::string jvmArgs;
    std::string gameArgs;

    bool                 overrideIsBase = false;  // 覆写区就是包根
    std::vector<QString> overrideDirs;            // 相对包根的覆写目录
    std::vector<PendingMod::Info> pending;
    std::string error;
};

// ============ 小工具 ============

/**
 * 创建临时解压目录
 *
 * @return 目录路径；失败返回空串
 */
std::string makeTempDir() {
    SYSTEMTIME st;
    GetLocalTime(&st);

    char buf[64];
    std::snprintf(buf, sizeof(buf), "imp_%04d%02d%02d_%02d%02d%02d",
        st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond);

    const std::string dir = PathResolver::getImportsDir() + "\\" + buf;
    if (!FileUtil::createDirectories(dir)) return std::string();
    return dir;
}

/**
 * 调用 tar.exe 解压
 *
 * @param sourceNfp 压缩包路径
 * @param destDir   解压目标目录
 * @return 成功返回 true
 */
bool unzipFile(const std::string& sourceNfp, const std::string& destDir) {
    if (sourceNfp.find('"') != std::string::npos
        || destDir.find('"') != std::string::npos) {
        Logger::instance().error(kLogModule, "整合包路径包含非法字符");
        return false;
    }

    const std::string cmd = "tar.exe -x -f \"" + sourceNfp + "\" -C \"" + destDir + "\"";
    const ProcessResult res = ProcessLauncher::executeAndWait(cmd, "", nullptr);
    if (res.exitCode != 0) {
        Logger::instance().error(kLogModule, "解压失败: " + res.output);
        return false;
    }
    return true;
}

/**
 * 校验压缩包条目路径是否安全
 *
 * @param entry 条目路径（zip 内以 / 分隔）
 * @return 不安全返回 true
 *
 * 注意事项：
 *   · 必须按段判断：名字里合法出现两个点（如 foo..bar.jar）不能误杀
 *   · 拒绝绝对路径、盘符、上跳段与 Windows 不允许的字符
 */
bool unsafeEntryPath(const QString& entry) {
    QString normalized = entry;
    normalized.replace('\\', '/');

    if (normalized.startsWith('/')) return true;
    if (normalized.size() >= 2 && normalized.at(1) == ':') return true;

    const QStringList segments = normalized.split('/', Qt::SkipEmptyParts);
    for (const QString& seg : segments) {
        if (seg == "." || seg == "..") return true;
        for (const QChar c : seg) {
            if (c.unicode() < 0x20) return true;
            if (QString("<>:\"|?*").contains(c)) return true;
        }
    }
    return false;
}

/**
 * 读取 zip 内文本文件
 *
 * @param zip  zip 对象
 * @param path 条目真实路径（大小写按压缩包内原样）
 * @param out  读出的 UTF-8 文本
 * @return 成功返回 true
 */
bool readZipText(QZipReader& zip, const QString& path, QString& out) {
    if (path.isEmpty()) return false;
    const QByteArray data = zip.fileData(path);
    if (data.isEmpty()) return false;
    out = QString::fromUtf8(data);
    return true;
}

/**
 * 从 JSON 取值并转成字符串（数字也能转）
 */
std::string idText(const nlohmann::json& obj, const char* key) {
    if (!obj.contains(key)) return std::string();
    if (obj[key].is_string()) return obj[key].get<std::string>();
    return obj[key].dump();
}

/**
 * 取文件名的最后一段
 */
QString lastSegment(const QString& path) {
    QString normalized = path;
    normalized.replace('\\', '/');
    const int slash = normalized.lastIndexOf('/');
    return slash >= 0 ? normalized.mid(slash + 1) : normalized;
}

/**
 * 校验整合包声明的 Minecraft 版本
 *
 * @param declared 包内声明的版本
 * @param error    失败原因
 * @return 兼容返回 true
 *
 * 注意事项：
 *   · 只接受精确的 1.20.1：游戏本体下载、加载器与资源版本都按它固定
 *   · 未声明版本同样拒绝，避免把来路不明的包直接铺进实例
 */
bool checkGameVersion(const std::string& declared, std::string& error) {
    if (declared.empty()) {
        error = "整合包没有声明 Minecraft 版本，无法确认是否兼容，已停止导入。";
        return false;
    }
    if (declared != kSupportedGameVersion) {
        error = "该整合包面向 Minecraft " + declared
              + "，而 NewFogL 当前只支持 " + kSupportedGameVersion + "。";
        return false;
    }
    return true;
}

/**
 * 校验并推导实例名
 *
 * @param options 导入选项
 * @param probe   探测结果
 * @return 合法实例名；无法确定时返回空串
 */
QString resolveInstanceName(const ImportOptions& options, const Probe& probe) {
    QString name = QString::fromStdString(options.targetInstanceName).trimmed();
    if (name.isEmpty()) name = probe.packName.trimmed();
    if (name.isEmpty()) {
        name = QFileInfo(QString::fromStdString(options.sourceNfpPath)).completeBaseName();
    }
    if (name.isEmpty()) return QString();
    // M09-005：改用 InstanceManager 的集中校验（非法字符、保留名、
    // 首尾点/空格等口径比原本地规则更严）
    if (!NewFogL::InstanceManager::isValidInstanceName(name.toStdString())) {
        return QString();
    }
    return name;
}

/**
 * 组装外来包的确认文案
 */
QString buildConfirmMessage(const Probe& probe) {
    QString msg = QString("检测到这是一个 %1，不是 NewFogL 整合包。\n\n"
                          "本次只能导入压缩包内已有的离线文件（模组、配置、存档等），"
                          "不会联网下载缺失模组，也不会安装游戏本体与加载器。")
                      .arg(QString::fromStdString(PackImporter::kindLabel(probe.kind)));

    if (!probe.pending.empty()) {
        msg += QString("\n\n包内声明的 %1 个需要另外获取的文件，会在 Mod 管理里显示为红色占位项，"
                       "打开后即可看到获取地址。")
                   .arg(probe.pending.size());
    }
    msg += "\n\n是否继续导入？";
    return msg;
}

// ============ 类型识别 ============

/**
 * 识别整合包
 *
 * @param zip 已打开的压缩包
 * @return 探测结果
 *
 * 文档依据：PCL 源码 ModModpack.vb 的类型判定顺序
 */
Probe probePack(QZipReader& zip) {
    Probe probe;

    // 1. 建立 小写路径 → 真实路径 的索引，同时做条目安全校验
    QHash<QString, QString> files;
    const QList<QZipReader::FileInfo> infos = zip.fileInfoList();
    for (const QZipReader::FileInfo& info : infos) {
        if (info.isDir) continue;
        if (unsafeEntryPath(info.filePath)) {
            probe.error = "整合包含有非法路径条目：" + info.filePath.toStdString();
            return probe;
        }
        files.insert(info.filePath.toLower(), info.filePath);
    }

    auto keyAt = [&files](const QString& base, const QString& name) -> QString {
        return files.value((base + name).toLower());
    };

    // 2. 找根前缀：先看包根，再看一级目录（对应 PCL 的 ArchiveBaseFolder）
    QStringList candidates;
    candidates << QString();
    for (auto it = files.constBegin(); it != files.constEnd(); ++it) {
        const QString path = it.value();
        const int slash = path.indexOf('/');
        if (slash <= 0) continue;
        const QString prefix = path.left(slash + 1);
        if (!candidates.contains(prefix)) candidates << prefix;
    }

    const QStringList keyFiles = {
        "manifest.json", "mcbbs.packmeta", "mmc-pack.json",
        "modrinth.index.json", "modpack.json", "modpack.zip", "modpack.mrpack"
    };

    QString base;
    bool baseFound = false;
    for (const QString& cand : candidates) {
        for (const QString& key : keyFiles) {
            if (!keyAt(cand, key).isEmpty()) {
                base = cand;
                baseFound = true;
                break;
            }
        }
        if (baseFound) break;
    }

    if (!baseFound) {
        // 没有任何关键文件：看是不是一整个游戏目录
        const QRegularExpression layout("^/versions/[^/]+/[^/]+\\.json$",
                                        QRegularExpression::CaseInsensitiveOption);
        bool clientFolder = false;
        for (auto it = files.constBegin(); it != files.constEnd(); ++it) {
            if (layout.match("/" + it.value()).hasMatch()) {
                clientFolder = true;
                break;
            }
        }

        probe.kind  = clientFolder ? PackKind::ClientFolder : PackKind::Unknown;
        probe.error = clientFolder
            ? "这个压缩包里是一整个游戏目录，不是整合包。请解压到单独文件夹后，用「选择文件夹」添加。"
            : "无法识别该压缩包的整合包类型，文件可能损坏或格式不受支持。";
        return probe;
    }

    probe.basePrefix = base;

    // 3. 读 manifest.json（.nfp 与 CurseForge / MCBBS 共用文件名）
    nlohmann::json manifest;
    bool hasManifest = false;
    {
        QString text;
        if (readZipText(zip, keyAt(base, "manifest.json"), text)) {
            try {
                manifest = nlohmann::json::parse(text.toStdString());
                hasManifest = true;
            } catch (const std::exception&) {
                probe.error = "整合包的 manifest.json 无法解析。";
                return probe;
            }
        }
    }

    // 4. .nfp：有 formatVersion 才认，避免被 PCL 规则误判成 CurseForge
    if (hasManifest && manifest.contains("formatVersion")) {
        probe.kind = PackKind::Nfp;

        const int formatVersion = manifest.value("formatVersion", 0);
        if (formatVersion != 1) {
            probe.error = "整合包版本过新，请升级 NewFogL（当前支持版本：1）。";
            return probe;
        }

        probe.packName      = QString::fromStdString(manifest.value("packName", std::string()));
        probe.gameVersion   = manifest.value("gameVersion", std::string());
        probe.loader        = manifest.value("loader", std::string());
        probe.loaderVersion = manifest.value("loaderVersion", std::string());
        probe.overrideIsBase = true;

        // M09-016 修复：接入 ManifestValidator 完整校验——此前该校验器
        // 无任何调用方，loader 合法性与 modCount/mods 一致性从未被查。
        // 兼容口径：manifest 不含 mods 键（旧版导出）时 modCount 记 0，
        // 一致性检查天然通过，老包不被误拒
        {
            PackManifest candidate;
            candidate.formatVersion = formatVersion;
            candidate.gameVersion = probe.gameVersion;
            candidate.loader = probe.loader;
            const bool hasModsList =
                manifest.contains("mods") && manifest["mods"].is_array();
            candidate.modCount = hasModsList
                ? manifest.value("modCount", 0)
                : 0;
            if (hasModsList) {
                candidate.mods.resize(manifest["mods"].size());
            }
            std::string manifestError;
            if (!ManifestValidator::validate(candidate, manifestError)) {
                probe.error = manifestError;
                return probe;
            }
        }

        // 声明了却不在包里的模组，留占位
        if (manifest.contains("mods") && manifest["mods"].is_array()) {
            for (const auto& m : manifest["mods"]) {
                const std::string rel = m.value("file", std::string());
                if (rel.empty()) continue;

                const QString entryPath = base + QString::fromStdString(rel);
                if (files.contains(entryPath.toLower())) continue;

                PendingMod::Info info;
                info.fileName    = lastSegment(QString::fromStdString(rel)).toStdString();
                info.displayName = m.value("modId", info.fileName);
                info.source      = "nfp";
                info.note        = "整合包未携带该文件，请联系整合包作者索取";
                probe.pending.push_back(info);
            }
        }
        return probe;
    }

    // 5. 其余类型按 PCL 的顺序判定
    QString text;

    if (!keyAt(base, "mcbbs.packmeta").isEmpty()
        || (hasManifest && manifest.contains("addons"))) {
        probe.kind = PackKind::Mcbbs;

        nlohmann::json meta = manifest;
        if (!keyAt(base, "mcbbs.packmeta").isEmpty()
            && readZipText(zip, keyAt(base, "mcbbs.packmeta"), text)) {
            try {
                meta = nlohmann::json::parse(text.toStdString());
            } catch (const std::exception&) {
                probe.error = "mcbbs.packmeta 无法解析。";
                return probe;
            }
        }

        probe.packName = QString::fromStdString(meta.value("name", std::string()));
        if (meta.contains("addons") && meta["addons"].is_array()) {
            for (const auto& addon : meta["addons"]) {
                const std::string id = addon.value("id", std::string());
                const std::string ver = addon.value("version", std::string());
                if (id == "game") probe.gameVersion = ver;
                else if (id == "forge") { probe.loader = "forge"; probe.loaderVersion = ver; }
                else if (id == "neoforge") { probe.loader = "neoforge"; probe.loaderVersion = ver; }
                else if (id == "fabric") { probe.loader = "fabric"; probe.loaderVersion = ver; }
            }
        }
        if (meta.contains("launchInfo") && meta["launchInfo"].is_object()) {
            const auto& launch = meta["launchInfo"];
            auto joinArray = [](const nlohmann::json& arr) -> std::string {
                if (!arr.is_array()) return std::string();
                std::string joined;
                for (const auto& v : arr) {
                    if (!v.is_string()) continue;
                    if (!joined.empty()) joined += ' ';
                    joined += v.get<std::string>();
                }
                return joined;
            };
            if (launch.contains("javaArgument")) probe.jvmArgs = joinArray(launch["javaArgument"]);
            if (launch.contains("launchArgument")) probe.gameArgs = joinArray(launch["launchArgument"]);
        }
        probe.overrideDirs.push_back(base + "overrides");
        return probe;
    }

    if (!keyAt(base, "mmc-pack.json").isEmpty()) {
        probe.kind = PackKind::Mmc;

        if (readZipText(zip, keyAt(base, "mmc-pack.json"), text)) {
            try {
                const nlohmann::json j = nlohmann::json::parse(text.toStdString());
                if (j.contains("components") && j["components"].is_array()) {
                    for (const auto& c : j["components"]) {
                        const std::string uid = c.value("uid", std::string());
                        const std::string ver = c.value("version", std::string());
                        if (uid == "net.minecraft") probe.gameVersion = ver;
                        else if (uid == "net.minecraftforge") { probe.loader = "forge"; probe.loaderVersion = ver; }
                        else if (uid == "net.neoforged") { probe.loader = "neoforge"; probe.loaderVersion = ver; }
                        else if (uid == "net.fabricmc.fabric-loader") { probe.loader = "fabric"; probe.loaderVersion = ver; }
                    }
                }
            } catch (const std::exception&) {
                probe.error = "mmc-pack.json 无法解析。";
                return probe;
            }
        }

        // 实例名与 JVM 参数在 instance.cfg 里
        if (readZipText(zip, keyAt(base, "instance.cfg"), text)) {
            const QStringList lines = text.split('\n');
            for (const QString& line : lines) {
                const QString trimmed = line.trimmed();
                if (trimmed.startsWith("name=")) {
                    probe.packName = trimmed.mid(5).trimmed();
                } else if (trimmed.startsWith("JvmArgs=")) {
                    probe.jvmArgs = trimmed.mid(8).remove('"').toStdString();
                } else if (trimmed.startsWith("JoinServerOnLaunchAddress=")) {
                    // MMC 的自动进服地址，迁到游戏参数
                    probe.gameArgs = "--server "
                                   + trimmed.mid(25).remove('"').toStdString();
                }
            }
        }

        // Prism 用 minecraft/，旧版用 .minecraft/
        probe.overrideDirs.push_back(base + "minecraft");
        probe.overrideDirs.push_back(base + ".minecraft");
        return probe;
    }

    if (!keyAt(base, "modrinth.index.json").isEmpty()) {
        probe.kind = PackKind::Modrinth;

        nlohmann::json j;
        if (readZipText(zip, keyAt(base, "modrinth.index.json"), text)) {
            try {
                j = nlohmann::json::parse(text.toStdString());
            } catch (const std::exception&) {
                probe.error = "modrinth.index.json 无法解析。";
                return probe;
            }
        }

        probe.packName = QString::fromStdString(j.value("name", std::string()));
        if (j.contains("dependencies") && j["dependencies"].is_object()) {
            const auto& dep = j["dependencies"];
            if (dep.contains("minecraft"))
                probe.gameVersion = dep["minecraft"].get<std::string>();
            if (dep.contains("forge")) {
                probe.loader = "forge";
                probe.loaderVersion = dep["forge"].get<std::string>();
            }
            if (dep.contains("neoforge")) {
                probe.loader = "neoforge";
                probe.loaderVersion = dep["neoforge"].get<std::string>();
            }
            if (dep.contains("fabric-loader")) {
                probe.loader = "fabric";
                probe.loaderVersion = dep["fabric-loader"].get<std::string>();
            }
        }

        // 包内不带文件的模组：记录下载地址，留占位
        if (j.contains("files") && j["files"].is_array()) {
            for (const auto& f : j["files"]) {
                const std::string path = f.value("path", std::string());
                if (path.empty()) continue;
                if (path.rfind("mods/", 0) != 0) continue;   // 只处理 mods 目录

                std::string clientEnv;
                if (f.contains("env") && f["env"].is_object()) {
                    clientEnv = f["env"].value("client", std::string("required"));
                }
                if (clientEnv == "unsupported") continue;

                PendingMod::Info info;
                info.fileName    = lastSegment(QString::fromStdString(path)).toStdString();
                info.displayName = info.fileName;
                info.source      = "modrinth";
                info.note        = (clientEnv == "optional") ? "可选文件" : "必装文件";
                if (f.contains("downloads") && f["downloads"].is_array()
                    && !f["downloads"].empty() && f["downloads"][0].is_string()) {
                    info.url     = f["downloads"][0].get<std::string>();
                    info.pageUrl = info.url;
                } else {
                    info.note += "；该条目没有可用下载地址";
                }
                probe.pending.push_back(info);
            }
        }

        probe.overrideDirs.push_back(base + "overrides");
        probe.overrideDirs.push_back(base + "client-overrides");
        return probe;
    }

    if (hasManifest) {
        // manifest.json 但没有 addons：CurseForge
        probe.kind = PackKind::CurseForge;
        probe.packName = QString::fromStdString(manifest.value("name", std::string()));

        if (manifest.contains("minecraft") && manifest["minecraft"].is_object()) {
            const auto& mc = manifest["minecraft"];
            if (mc.contains("version")) probe.gameVersion = mc["version"].get<std::string>();
            if (mc.contains("modLoaders") && mc["modLoaders"].is_array()) {
                for (const auto& l : mc["modLoaders"]) {
                    const std::string id = l.value("id", std::string());
                    if (id.rfind("forge-", 0) == 0) {
                        probe.loader = "forge"; probe.loaderVersion = id.substr(6);
                    } else if (id.rfind("neoforge-", 0) == 0) {
                        probe.loader = "neoforge"; probe.loaderVersion = id.substr(9);
                    } else if (id.rfind("fabric-", 0) == 0) {
                        probe.loader = "fabric"; probe.loaderVersion = id.substr(7);
                    }
                }
            }
        }

        const std::string overrides = manifest.value("overrides", std::string("overrides"));
        if (overrides == "." || overrides == "./") {
            probe.overrideIsBase = true;
        } else {
            probe.overrideDirs.push_back(base + QString::fromStdString(overrides));
        }

        // CurseForge 只给项目与文件 ID，没有直链，也没有文件名
        if (manifest.contains("files") && manifest["files"].is_array()) {
            for (const auto& f : manifest["files"]) {
                const std::string projectId = idText(f, "projectID");
                const std::string fileId    = idText(f, "fileID");
                if (projectId.empty() || fileId.empty()) continue;

                PendingMod::Info info;
                info.fileName    = "curseforge-" + projectId + "-" + fileId + ".jar";
                info.displayName = "CurseForge 项目 " + projectId + " 的文件 " + fileId;
                info.source      = "curseforge";
                info.projectId   = projectId;
                info.fileId      = fileId;
                info.pageUrl     = "https://www.curseforge.com/projects/" + projectId;
                info.note        = f.value("required", true) ? "必装文件" : "可选文件";
                probe.pending.push_back(info);
            }
        }
        return probe;
    }

    if (!keyAt(base, "modpack.json").isEmpty()) {
        probe.kind = PackKind::Hmcl;
        if (readZipText(zip, keyAt(base, "modpack.json"), text)) {
            try {
                const nlohmann::json j = nlohmann::json::parse(text.toStdString());
                probe.packName = QString::fromStdString(j.value("name", std::string()));
                if (j.contains("gameVersion"))
                    probe.gameVersion = j["gameVersion"].get<std::string>();
            } catch (const std::exception&) {
                probe.error = "modpack.json 无法解析。";
                return probe;
            }
        }
        probe.overrideDirs.push_back(base + "minecraft");
        return probe;
    }

    if (!keyAt(base, "modpack.zip").isEmpty()
        || !keyAt(base, "modpack.mrpack").isEmpty()) {
        probe.kind  = PackKind::LauncherPack;
        probe.error = "该压缩包自带启动器，不是可以导入的整合包。请直接解压后运行它自带的启动器。";
        return probe;
    }

    probe.kind  = PackKind::Unknown;
    probe.error = "无法识别该压缩包的整合包类型，文件可能损坏或格式不受支持。";
    return probe;
}

// ============ 文件搬运 ============

/**
 * 在目标目录里取一个不冲突的文件名
 */
QString uniqueName(const QString& dirPath, const QString& fileName) {
    const QFileInfo fi(fileName);
    const QString base = fi.completeBaseName();
    const QString suffix = fi.suffix().isEmpty() ? QString() : "." + fi.suffix();

    QString candidate = fileName;
    int index = 2;
    while (QFileInfo::exists(dirPath + "/" + candidate)) {
        candidate = QString("%1 (%2)%3").arg(base).arg(index).arg(suffix);
        ++index;
    }
    return candidate;
}

/**
 * 原子替换式复制（M09-003）
 *
 * 先拷到同目录临时文件，完整落盘后用 MoveFileExW(REPLACE_EXISTING)
 * 原子替换目标——取代原先"先 remove 再 copy"的写法，中途失败时
 * 目标文件（用户的旧配置）保持完整，不再新旧皆失
 *
 * @param srcPath    源文件
 * @param targetPath 目标文件
 * @return 成功返回 true
 */
bool copyReplaceAtomically(const QString& srcPath, const QString& targetPath) {
    const QString tmpPath = targetPath + ".nfwtmp";
    QFile::remove(tmpPath);
    if (!QFile::copy(srcPath, tmpPath)) {
        QFile::remove(tmpPath);
        return false;
    }
    if (!MoveFileExW(reinterpret_cast<const wchar_t*>(tmpPath.utf16()),
                     reinterpret_cast<const wchar_t*>(targetPath.utf16()),
                     MOVEFILE_REPLACE_EXISTING)) {
        QFile::remove(tmpPath);
        return false;
    }
    return true;
}

/**
 * 递归复制目录内容
 *
 * @param src              源目录
 * @param dst              目标目录
 * @param renameOnConflict 重名时追加序号；false 时覆盖
 * @param copied           成功复制文件数（可空）
 * @param failed           失败文件数（可空）
 * @return 全部成功返回 true
 *
 * 期望效果：mods 绝不覆盖用户已有文件，其余配置按整合包为准
 */
bool copyTree(const QString& src, const QString& dst, bool renameOnConflict,
              int* copied, int* failed) {
    QDir srcDir(src);
    if (!srcDir.exists()) return true;
    if (!QDir().mkpath(dst)) return false;

    bool ok = true;

    const QFileInfoList files =
        srcDir.entryInfoList(QDir::Files | QDir::Hidden | QDir::System);
    for (const QFileInfo& fi : files) {
        QString targetName = fi.fileName();
        const QString targetPath = dst + "/" + targetName;

        if (QFileInfo::exists(targetPath)) {
            if (renameOnConflict) {
                targetName = uniqueName(dst, targetName);
            } else {
                // M09-003：覆盖也走原子替换，先删后拷会"新旧皆损"
                if (copyReplaceAtomically(fi.absoluteFilePath(), targetPath)) {
                    if (copied) ++(*copied);
                } else {
                    if (failed) ++(*failed);
                    ok = false;
                }
                continue;
            }
        }

        if (QFile::copy(fi.absoluteFilePath(), dst + "/" + targetName)) {
            if (copied) ++(*copied);
        } else {
            if (failed) ++(*failed);
            ok = false;
        }
    }

    const QFileInfoList dirs = srcDir.entryInfoList(
        QDir::Dirs | QDir::NoDotAndDotDot | QDir::Hidden | QDir::System);
    for (const QFileInfo& di : dirs) {
        if (!copyTree(di.absoluteFilePath(), dst + "/" + di.fileName(),
                      renameOnConflict, copied, failed)) {
            ok = false;
        }
    }
    return ok;
}

/**
 * 把"包根即覆写区"的内容复制出来，跳过元数据文件
 */
void copyBaseExceptMetadata(const QString& baseDir, const QString& dst) {
    QDir src(baseDir);
    if (!src.exists()) return;

    QStringList meta;
    for (const char* name : kMetaFiles) meta << QString::fromLatin1(name);

    const QFileInfoList files = src.entryInfoList(QDir::Files | QDir::Hidden);
    for (const QFileInfo& fi : files) {
        if (meta.contains(fi.fileName(), Qt::CaseInsensitive)) continue;
        QDir().mkpath(dst);
        // M09-003：覆盖走原子替换，不再先删后拷
        copyReplaceAtomically(fi.absoluteFilePath(), dst + "/" + fi.fileName());
    }

    const QFileInfoList dirs = src.entryInfoList(QDir::Dirs | QDir::NoDotAndDotDot);
    for (const QFileInfo& di : dirs) {
        copyTree(di.absoluteFilePath(), dst + "/" + di.fileName(), false, nullptr, nullptr);
    }
}

/**
 * 把各类型覆写目录搬进 norm 目录
 */
void composeOverrides(const Probe& probe, const QString& tempDir, const QString& normDir) {
    if (probe.overrideIsBase) {
        copyBaseExceptMetadata(tempDir + "/" + probe.basePrefix, normDir);
        return;
    }

    for (const QString& rel : probe.overrideDirs) {
        const QString src = tempDir + "/" + rel;
        if (!QDir(src).exists()) continue;
        copyTree(src, normDir, false, nullptr, nullptr);
    }
}

/**
 * 统一目录名
 *
 * 期望效果：.nfp 里的 configs 与外来包的 config 落到同一处，
 * 因为 Junction 映射的是 Minecraft 标准的 config
 */
void normalizeLayout(const QString& normDir) {
    const QString configs = normDir + "/configs";
    const QString config  = normDir + "/config";

    if (!QDir(configs).exists()) return;
    if (QDir(config).exists()) {
        // 两边都有时合并，让 config 作为最终目录
        copyTree(configs, config, true, nullptr, nullptr);
        FileUtil::deleteDirectory(configs.toStdString());
        return;
    }
    QDir().rename(configs, config);
}

/**
 * 递归统计 jar 数量
 */
int countJars(const QString& dir) {
    QDir d(dir);
    if (!d.exists()) return 0;

    int total = 0;
    const QFileInfoList files = d.entryInfoList(QStringList() << "*.jar", QDir::Files);
    total += files.size();

    const QFileInfoList dirs = d.entryInfoList(QDir::Dirs | QDir::NoDotAndDotDot);
    for (const QFileInfo& sub : dirs) total += countJars(sub.absoluteFilePath());
    return total;
}

}  // namespace

std::string PackImporter::kindLabel(PackKind kind) {
    switch (kind) {
    case PackKind::Nfp:          return "NewFogL 整合包";
    case PackKind::CurseForge:   return "CurseForge 整合包";
    case PackKind::Modrinth:     return "Modrinth 整合包";
    case PackKind::Hmcl:         return "HMCL 整合包";
    case PackKind::Mmc:          return "MultiMC 整合包";
    case PackKind::Mcbbs:        return "MCBBS 整合包";
    case PackKind::LauncherPack: return "自带启动器的压缩包";
    case PackKind::ClientFolder: return "完整游戏目录";
    case PackKind::Unknown:      return "无法识别的压缩包";
    }
    return "无法识别的压缩包";
}

ImportResult PackImporter::importPack(
    const ImportOptions& options,
    std::function<void(const std::string&)> onProgress) {

    ImportResult result;

    auto report = [&](const std::string& msg) {
        Logger::instance().info(kLogModule, msg);
        if (onProgress) onProgress(msg);
    };

    // ---- 1. 打开并识别 ----
    report("打开整合包: " + options.sourceNfpPath);
    if (!FileUtil::isFile(options.sourceNfpPath)) {
        result.errorMsg = "整合包文件不存在。";
        return result;
    }

    QZipReader zip(QString::fromStdString(options.sourceNfpPath));
    if (!zip.isReadable()) {
        result.errorMsg = "无法打开整合包，文件可能损坏或为不支持的压缩格式。";
        return result;
    }

    report("识别整合包类型...");
    const Probe probe = probePack(zip);
    result.packKindLabel = kindLabel(probe.kind);

    if (!probe.error.empty()) {
        result.errorMsg = probe.error;
        return result;
    }

    // ---- 2. 版本校验：必须在确认框之前完成 ----
    report("校验整合包版本...");
    std::string versionError;
    if (!checkGameVersion(probe.gameVersion, versionError)) {
        result.errorMsg = versionError;
        return result;
    }
    result.gameVersion  = probe.gameVersion;
    result.pendingCount = static_cast<int>(probe.pending.size());

    // ---- 3. 外来包先确认，不落盘 ----
    if (probe.kind != PackKind::Nfp && !options.allowForeignPack) {
        result.instanceName   = resolveInstanceName(options, probe).toStdString();
        result.needsConfirm   = true;
        result.confirmMessage = buildConfirmMessage(probe).toStdString();
        return result;
    }

    // ---- 4. 确定实例名 ----
    const QString instanceName = resolveInstanceName(options, probe);
    if (instanceName.isEmpty()) {
        result.errorMsg = "无法确定实例名：包内没有可用名称，请手动输入后再导入。";
        return result;
    }
    result.instanceName = instanceName.toStdString();

    if (InstanceManager::exists(result.instanceName)) {
        result.errorMsg = "同名实例已存在：" + result.instanceName;
        return result;
    }

    // ---- 5. 解压到临时目录 ----
    report("创建临时目录...");
    const std::string tempDir = makeTempDir();
    if (tempDir.empty()) {
        result.errorMsg = "无法创建临时目录。";
        return result;
    }

    report("正在解压...");
    if (!unzipFile(options.sourceNfpPath, tempDir)) {
        result.errorMsg = "解压失败，可能不是有效的 zip 压缩包。";
        FileUtil::deleteDirectory(tempDir);
        return result;
    }

    // ---- 6. 归一化为 norm 目录 ----
    report("整理覆写文件...");
    const QString normDir = QString::fromStdString(tempDir) + "/norm";
    FileUtil::createDirectories(normDir.toStdString());
    composeOverrides(probe, QString::fromStdString(tempDir), normDir);
    normalizeLayout(normDir);

    // ---- 7. 创建实例 ----
    report("创建实例配置...");
    InstanceConfig cfg;
    cfg.instanceName  = result.instanceName;
    cfg.gameVersion   = probe.gameVersion;
    // 包清单里的 loader 只用于识别包类型，不写进实例：
    // 共存模式下 mod 的归属由扫描器按 jar 自己判断

    InstanceManager::createInstanceDirectories(result.instanceName);
    if (!InstanceManager::save(cfg)) {
        result.errorMsg = "创建实例配置失败。";
        FileUtil::deleteDirectory(tempDir);
        return result;
    }

    // ---- 8. 按落点搬运 ----
    report("复制文件到实例目录...");
    const QString modsRoot  = QString::fromStdString(
        PathResolver::getInstanceModsDir(result.instanceName));
    const QString cacheRoot = QString::fromStdString(
        PathResolver::getInstanceCacheDir(result.instanceName));
    const QString verRoot   = QString::fromStdString(
        PathResolver::getInstanceDir(result.instanceName));

    const QStringList standardDirs = {
        "config", "defaultconfigs", "saves",
        "resourcepacks", "shaderpacks", "screenshots"
    };

    result.modCount = countJars(normDir + "/mods");

    int copied = 0;
    int failed = 0;

    QDir norm(normDir);
    const QFileInfoList normDirs =
        norm.entryInfoList(QDir::Dirs | QDir::NoDotAndDotDot, QDir::Name);

    for (const QFileInfo& di : normDirs) {
        const QString dirName = di.fileName().toLower();

        if (dirName == "mods") {
            // mod 源目录：加载器扫描这里，重名绝不覆盖
            copyTree(di.absoluteFilePath(), modsRoot, true, &copied, &failed);
        } else if (standardDirs.contains(dirName)) {
            copyTree(di.absoluteFilePath(), cacheRoot + "/" + di.fileName(),
                     false, &copied, &failed);
        }
        // 其余目录放到第 10 步，等 Junction 建好再写
    }

    // ---- 9. 同步 Junction ----
    report("同步实例目录...");
    JunctionSync::syncAll(result.instanceName);

    // ---- 10. 根文件与其它目录直接放版本目录 ----
    const QFileInfoList normFiles =
        norm.entryInfoList(QDir::Files | QDir::Hidden, QDir::Name);
    for (const QFileInfo& fi : normFiles) {
        // M09-003：根文件覆盖同样走原子替换
        copyReplaceAtomically(fi.absoluteFilePath(),
                              verRoot + "/" + fi.fileName());
    }
    for (const QFileInfo& di : normDirs) {
        const QString dirName = di.fileName().toLower();
        if (dirName == "mods" || standardDirs.contains(dirName)) continue;
        copyTree(di.absoluteFilePath(), verRoot + "/" + di.fileName(),
                 false, &copied, &failed);
    }

    // ---- 11. 迁移包内声明的 JVM / 游戏参数 ----
    if (!probe.jvmArgs.empty() || !probe.gameArgs.empty()) {
        QSettings settings("NewFogL", "Launcher");
        const QString prefix = "instance/" + instanceName + "/";
        if (!probe.jvmArgs.empty())
            settings.setValue(prefix + "jvmArgs", QString::fromStdString(probe.jvmArgs));
        if (!probe.gameArgs.empty())
            settings.setValue(prefix + "gameArgs", QString::fromStdString(probe.gameArgs));
    }

    // ---- 12. 给线上文件留占位 ----
    report("生成待下载占位文件...");
    int pendingWritten = 0;
    for (const PendingMod::Info& info : probe.pending) {
        // 真文件已经放进去了，就不必再留占位
        const QString realPath =
            modsRoot + "/" + QString::fromStdString(info.fileName);
        if (FileUtil::exists(realPath.toStdString())) continue;
        if (PendingMod::write(modsRoot.toStdString(), info)) ++pendingWritten;
    }
    result.pendingCount = pendingWritten;

    // ---- 13. 收尾 ----
    report("清理临时文件...");
    FileUtil::deleteDirectory(tempDir);

    if (failed > 0) {
        Logger::instance().warn(kLogModule,
            "导入时有 " + std::to_string(failed) + " 个文件复制失败");
    }

    report("导入完成");
    result.success = true;
    return result;
}

}  // namespace NewFogL
