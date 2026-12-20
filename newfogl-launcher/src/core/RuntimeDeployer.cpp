#include "core/RuntimeDeployer.h"

#include <QByteArray>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QString>
#include <QStringList>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/Sha1.h"
#include "java/JavaModules.h"
#include "process/ProcessLauncher.h"

/**
 * RuntimeDeployer.cpp - 内置资源释放与校验实现
 *
 * 说明：
 *   · 资源以 qrc 形式挂在 :/runtime/<name>.zip 与 :/loader/newfog-loader.jar
 *   · 解压交给 tar.exe（Windows 10 自带，且支持 zip）
 *   · 校验 JRE 时跑一次 java --list-modules，逐项核对必需模块，
 *     能发现"文件在但缺模块"的情况（缺 java.desktop / java.compiler
 *     这类问题只在游戏启动时才炸，靠 java -version 是查不出来的）
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

namespace {

constexpr const char* kLogModule = "Runtime";

/**
 * 判断 JRE 是否真的可用
 *
 * 说明：
 *   · 模块清单与解析统一由 JavaModules 负责，
 *     这里不再维护第二份副本，避免改一处漏一处
 *
 * @param dir     JRE 根目录
 * @param missing 输出：缺失的模块名或失败原因；可为空指针
 * @return 能正常列出模块且包含全部必需模块时返回 true
 */
bool jreUsable(const QString& dir, QString* missing = nullptr) {
    if (missing != nullptr) missing->clear();

    const QString javaExe = dir + "/bin/java.exe";
    if (!QFileInfo::exists(javaExe) || QFileInfo(javaExe).size() <= 0) {
        if (missing != nullptr) *missing = "bin/java.exe";
        return false;
    }

    const JavaModuleReport report =
        JavaModules::inspect(javaExe.toStdString());
    if (!report.launched) {
        if (missing != nullptr) {
            *missing = QString::fromStdString(report.describe());
        }
        return false;
    }
    if (!report.missing.empty()) {
        if (missing != nullptr) {
            *missing = QString::fromStdString(
                JavaModules::join(report.missing));
        }
        return false;
    }
    return true;
}

/**
 * 读取内嵌加载器目录 jar 的 SHA-1
 *
 * @param fileName 资源文件名（newfog-loader.jar / newfog-forge-adapter.jar）
 * @return SHA-1；未内嵌或读取失败返回空串
 */
std::string embeddedLoaderJarSha(const QString& fileName) {
    const QString resource = QString(":/loader/") + fileName;
    if (!QFileInfo::exists(resource)) return "";

    QFile file(resource);
    if (!file.open(QIODevice::ReadOnly)) return "";

    const QByteArray bytes = file.readAll();
    file.close();
    return Sha1::ofBytes(bytes.constData(),
                         static_cast<std::size_t>(bytes.size()));
}

/**
 * 读取内嵌运行环境压缩包的 SHA-1
 *
 * @param name jre-17 / jre-21
 * @return SHA-1；未内嵌或读取失败返回空串
 */
std::string embeddedRuntimeSha(const QString& name) {
    const QString resource = ":/runtime/" + name + ".zip";
    if (!QFileInfo::exists(resource)) return "";

    QFile file(resource);
    if (!file.open(QIODevice::ReadOnly)) return "";

    const QByteArray bytes = file.readAll();
    file.close();
    return Sha1::ofBytes(bytes.constData(),
                         static_cast<std::size_t>(bytes.size()));
}

/**
 * 校验 core 目录里的加载器 jar 与内嵌版本是否一致
 *
 * 口径（与 07 号文档"兜底必须可见"一致）：
 *   · 内嵌了：core 目录里必须存在且 SHA-1 一致，否则不一致
 *   · 未内嵌：按开发期外部 jar 处理，只有 core 目录里也没有才算缺失
 *     （ForgeRoomLoader 找不到适配 jar 会按 L4 让 Forge 房间崩，
 *      这里必须提前把缺失说出来，不能让它变成运行期才炸的哑弹）
 *
 * @param fileName  jar 文件名
 * @param detail    输出：缺失或不一致的原因；可为空指针
 * @return 可用返回 true
 */
bool loaderJarUsable(const QString& fileName, QString* detail = nullptr) {
    if (detail != nullptr) detail->clear();

    const QString target =
        QString::fromStdString(PathResolver::getNewFogLDir()) + "/core/" + fileName;
    const std::string expected = embeddedLoaderJarSha(fileName);

    if (expected.empty()) {
        if (QFileInfo::exists(target)) return true;   // 未内嵌，交给外部 jar
        if (detail != nullptr) *detail = fileName + " 未内置且 core 目录里也没有";
        return false;
    }

    if (!QFileInfo::exists(target)) {
        if (detail != nullptr) *detail = fileName + " 未释放到 core 目录";
        return false;
    }
    if (Sha1::ofFile(target.toStdString()) != expected) {
        if (detail != nullptr) *detail = fileName + " 与内置版本不一致";
        return false;
    }
    return true;
}

/**
 * 释放单个运行环境
 *
 * @param runtimeRoot runtime 目录
 * @param name        jre-17 / jre-21
 * @param force       true 时即使已存在也重新解压
 * @param error       失败原因
 * @return 成功返回 true
 */
bool deployOne(const QString& runtimeRoot,
               const QString& name,
               bool force,
               std::string& error) {
    const QString target = runtimeRoot + "/" + name;
    const std::string expectedSha = embeddedRuntimeSha(name);

    QString lack;
    if (!force && !jreUsable(target, &lack) && QDir(target).exists()) {
        Logger::instance().warn(kLogModule,
            (name + " 已存在但不可用（" + lack + "），重新释放").toStdString());
    }

    if (!force && jreUsable(target)) {
        // 内嵌包换过版本时，旧解压结果必须重新释放，
        // 否则升级 exe 后仍会跑着缺少模块的旧 JRE
        bool sameAsEmbedded = expectedSha.empty();
        if (!expectedSha.empty()) {
            QFile marker(target + "/.runtime-sha1");
            if (marker.open(QIODevice::ReadOnly)) {
                const QString recorded =
                    QString::fromUtf8(marker.readAll()).trimmed();
                marker.close();
                sameAsEmbedded =
                    (recorded == QString::fromStdString(expectedSha));
            }
        }

        if (sameAsEmbedded) {
            Logger::instance().info(kLogModule,
                (name + " 已存在且校验通过，跳过释放").toStdString());
            return true;
        }

        Logger::instance().info(kLogModule,
            (name + " 内嵌包已更新，重新释放").toStdString());
    }

    const QString resource = ":/runtime/" + name + ".zip";
    if (!QFileInfo::exists(resource)) {
        Logger::instance().warn(kLogModule,
            ("未内置 " + name + ".zip，跳过释放").toStdString());
        return true;
    }

    const QString tmpDir = target + ".tmp";
    const QString tmpZip = runtimeRoot + "/" + name + ".zip.tmp";

    QDir(tmpDir).removeRecursively();
    if (!QDir().mkpath(tmpDir)) {
        error = "无法创建临时目录: " + tmpDir.toStdString();
        return false;
    }

    QFile::setPermissions(tmpZip,
        QFileDevice::ReadOwner | QFileDevice::WriteOwner);
    QFile::remove(tmpZip);
    if (!QFile::copy(resource, tmpZip)) {
        error = "无法写出临时压缩包: " + tmpZip.toStdString();
        QDir(tmpDir).removeRecursively();
        return false;
    }

    // qrc 里的资源是只读属性，复制出来会继承只读，导致后面删不掉
    QFile::setPermissions(tmpZip,
        QFileDevice::ReadOwner | QFileDevice::WriteOwner);

    if (tmpZip.contains('"') || tmpDir.contains('"')) {
        error = "临时路径包含非法字符";
        QFile::remove(tmpZip);
        QDir(tmpDir).removeRecursively();
        return false;
    }

    Logger::instance().info(kLogModule,
        ("正在释放 " + name + "，首次启动会稍慢").toStdString());

    const std::string cmd = "tar.exe -x -f \"" + tmpZip.toStdString()
                          + "\" -C \"" + tmpDir.toStdString() + "\"";
    const ProcessResult result = ProcessLauncher::executeAndWait(cmd, "", nullptr);

    QFile::remove(tmpZip);

    QString tmpLack;
    if (result.exitCode != 0 || !jreUsable(tmpDir, &tmpLack)) {
        error = "释放 " + name.toStdString() + " 失败";
        if (!tmpLack.isEmpty()) {
            error += "：缺少模块 " + tmpLack.toStdString();
        } else {
            error += "，请检查磁盘空间";
        }
        QDir(tmpDir).removeRecursively();
        return false;
    }

    // M09-003 修复：目录替换改为"旧目录先让位成 .old → 新目录就位 →
    // 删 .old"三步——断电时要么旧运行时完整可用、要么新版完整就位，
    // 不再出现先删后改名两头皆失的窗口；新目录就位失败时把 .old
    // 改回原名保住旧版
    const QString oldDir = target + ".old";
    if (QDir(oldDir).exists()) QDir(oldDir).removeRecursively();
    bool movedOld = false;
    if (QDir(target).exists()) {
        movedOld = QDir().rename(target, oldDir);
        if (!movedOld) {
            error = "无法备份旧运行时目录: " + target.toStdString();
            QDir(tmpDir).removeRecursively();
            return false;
        }
    }
    if (!QDir().rename(tmpDir, target)) {
        error = "无法重命名 " + tmpDir.toStdString() + " 为 " + target.toStdString();
        if (movedOld) {
            QDir().rename(oldDir, target);
        }
        QDir(tmpDir).removeRecursively();
        return false;
    }
    if (movedOld) QDir(oldDir).removeRecursively();

    // 记录内嵌包指纹：下次 exe 升级、内嵌 zip 变化时据此判断是否需要重新释放
    if (!expectedSha.empty()) {
        QFile marker(target + "/.runtime-sha1");
        if (marker.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
            marker.write(expectedSha.c_str());
            marker.close();
        }
    }

    Logger::instance().info(kLogModule,
        (name + " 释放完成").toStdString());
    return true;
}

}  // namespace

std::string EnvironmentStatus::summary() const {
    if (allOk()) return "自带环境完整";

    std::string text;
    if (!jre17Ok) text += "· JRE 17 缺失、无法运行或缺少必需模块\n";
    if (!jre21Ok) text += "· JRE 21 缺失、无法运行或缺少必需模块\n";
    if (!loaderOk) text += "· NewFog 加载器 jar 缺失或与内置版本不一致\n";
    if (!adapterOk) {
        text += "· Forge 部署定位器 jar 缺失或与内置版本不一致"
                "（Forge 房间的部署区模组无法进官方发现链）\n";
    }

    if (!text.empty() && text.back() == '\n') text.pop_back();
    return text;
}

EnvironmentStatus RuntimeDeployer::verify() {
    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());

    EnvironmentStatus status;

    QString lack17;
    QString lack21;
    QString lackLoader;
    QString lackAdapter;
    status.jre17Ok    = jreUsable(root + "/jre-17", &lack17);
    status.jre21Ok    = jreUsable(root + "/jre-21", &lack21);
    status.loaderOk   = loaderJarUsable("newfog-loader.jar", &lackLoader);
    status.adapterOk  = loaderJarUsable("newfog-forge-adapter.jar", &lackAdapter);

    if (!lack17.isEmpty()) {
        Logger::instance().warn(kLogModule,
            ("jre-17 缺少模块: " + lack17).toStdString());
    }
    if (!lack21.isEmpty()) {
        Logger::instance().warn(kLogModule,
            ("jre-21 缺少模块: " + lack21).toStdString());
    }
    if (!lackLoader.isEmpty()) {
        Logger::instance().warn(kLogModule, "加载器校验: " + lackLoader.toStdString());
    }
    if (!lackAdapter.isEmpty()) {
        Logger::instance().warn(kLogModule, "加载器校验: " + lackAdapter.toStdString());
    }

    Logger::instance().debug(kLogModule,
        "自带环境校验: " + status.summary());
    return status;
}

bool RuntimeDeployer::ensureDeployed(std::string& error) {
    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());
    if (!QDir().mkpath(root)) {
        error = "无法创建 runtime 目录: " + root.toStdString();
        return false;
    }

    if (!deployOne(root, "jre-17", false, error)) return false;
    if (!deployOne(root, "jre-21", false, error)) return false;
    return true;
}

namespace {

/**
 * 释放单个内嵌加载器 jar 到 NewFogL\core
 *
 * @param fileName  jar 文件名（同时也是 core 目录里的目标名）
 * @param error     失败原因
 * @return 成功或无需释放返回 true
 */
bool deployOneLoaderJar(const QString& fileName, std::string& error) {
    const QString resource = QString(":/loader/") + fileName;
    if (!QFileInfo::exists(resource)) {
        Logger::instance().warn(kLogModule,
            "未内置 " + fileName.toStdString()
            + "，跳过释放（开发期请直接放置 NewFogL\\core\\"
            + fileName.toStdString() + "）");
        return true;
    }

    const QString coreDir =
        QString::fromStdString(PathResolver::getNewFogLDir()) + "/core";
    const QString target = coreDir + "/" + fileName;

    // 读一遍内嵌内容，既用于比对也用于确认真实存在
    QFile embedded(resource);
    if (!embedded.open(QIODevice::ReadOnly)) {
        error = "无法读取内置 " + fileName.toStdString();
        return false;
    }
    const QByteArray bytes = embedded.readAll();
    embedded.close();

    // 内容一致就跳过，避免每次启动都覆盖磁盘文件
    const std::string embeddedSha =
        Sha1::ofBytes(bytes.constData(), static_cast<std::size_t>(bytes.size()));
    if (!embeddedSha.empty() && QFileInfo::exists(target)) {
        const std::string localSha = Sha1::ofFile(target.toStdString());
        if (embeddedSha == localSha) {
            return true;
        }
    }

    if (!QDir().mkpath(coreDir)) {
        error = "无法创建 NewFog 加载器目录: " + coreDir.toStdString();
        return false;
    }

    const QString tmp = target + ".tmp";
    QFile::setPermissions(tmp, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
    QFile::remove(tmp);
    if (!QFile::copy(resource, tmp)) {
        error = "无法写出加载器临时文件: " + tmp.toStdString();
        return false;
    }

    // 资源继承只读属性，先改成可写，否则覆盖旧版本时会失败
    QFile::setPermissions(tmp, QFileDevice::ReadOwner | QFileDevice::WriteOwner);

    QFile::setPermissions(target, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
    QFile::remove(target);
    if (!QFile::rename(tmp, target)) {
        error = "无法写入加载器 jar: " + target.toStdString();
        QFile::remove(tmp);
        return false;
    }

    Logger::instance().info(kLogModule,
        ("加载器 jar 已释放: " + target.toStdString()));
    return true;
}

}  // namespace

bool RuntimeDeployer::ensureLoaderDeployed(std::string& error) {
    // loader 本体与 Forge 部署定位器适配 jar 必须成对释放：
    // ForgeRoomLoader 按 loader 的 code source 同级目录找适配 jar，
    // 缺失按 L4 上抛（07 号文档 1.5 节），所以这里任何一个写失败都返回 false
    if (!deployOneLoaderJar("newfog-loader.jar", error)) return false;
    if (!deployOneLoaderJar("newfog-forge-adapter.jar", error)) return false;
    return true;
}

bool RuntimeDeployer::ensureConfigDeployed(std::string& error) {
    const QString dir =
        QString::fromStdString(PathResolver::getNewFogLDir());
    // 命名刻意避开 "config"：Windows 大小写不敏感，防止与全局配置
    // NewFogL-config.json 构成同目录碰撞
    const QString target = dir + "/newfogl-runtime.json";

    // 玩家可能已经改过版本号，已有文件一律不动
    if (QFileInfo::exists(target)) {
        return true;
    }

    if (!QDir().mkpath(dir)) {
        error = "无法创建配置目录: " + dir.toStdString();
        return false;
    }

    // 模板字段与 RuntimeCatalog（C++ / Java）的默认值保持一致
    static const char* const kTemplate =
        "{\n"
        "  \"schemaVersion\": 1,\n"
        "  \"gameVersion\": \"1.20.1\",\n"
        "  \"loaderJava\": 21,\n"
        "  \"gameJava\": 17,\n"
        "  \"installerJava\": 21,\n"
        "  \"forgeVersion\": \"47.4.28\",\n"
        "  \"neoforgeVersion\": \"47.1.106\",\n"
        "  \"fabricVersion\": \"0.20.1\"\n"
        "}\n";

    const QString tmp = target + ".tmp";
    QFile::setPermissions(tmp, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
    QFile::remove(tmp);

    QFile file(tmp);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        error = "无法写出配置模板: " + tmp.toStdString();
        return false;
    }
    file.write(kTemplate);
    file.close();

    QFile::remove(target);
    if (!QFile::rename(tmp, target)) {
        error = "无法写入配置模板: " + target.toStdString();
        QFile::remove(tmp);
        return false;
    }

    Logger::instance().info(kLogModule,
        "已释放玩家可编辑配置: " + target.toStdString());
    return true;
}

bool RuntimeDeployer::ensureBundledMods(const std::string& loader,
                                        const std::string& modsDir,
                                        std::string& error) {
    // 只有 Fabric 需要内嵌依赖：Forge / NeoForge 的依赖由安装器脚本处理
    if (loader != "fabric") {
        return true;
    }

    const QDir bundled(":/mods");
    if (!bundled.exists()) {
        return true;
    }

    const QStringList files =
        bundled.entryList(QStringList() << "*.jar", QDir::Files);
    if (files.isEmpty()) {
        return true;
    }

    const QString targetDir = QString::fromStdString(modsDir);
    if (!QDir().mkpath(targetDir)) {
        error = "无法创建实例 mods 目录: " + targetDir.toStdString();
        return false;
    }

    for (const QString& name : files) {
        const QString resource = ":/mods/" + name;
        const QString target = targetDir + "/" + name;

        QFile embedded(resource);
        if (!embedded.open(QIODevice::ReadOnly)) {
            error = "无法读取内嵌模组: " + resource.toStdString();
            return false;
        }
        const QByteArray bytes = embedded.readAll();
        embedded.close();

        // 内容一致就跳过，避免每次启动都重复拷贝
        const std::string embeddedSha =
            Sha1::ofBytes(bytes.constData(), static_cast<std::size_t>(bytes.size()));
        if (!embeddedSha.empty() && QFileInfo::exists(target)) {
            if (embeddedSha == Sha1::ofFile(target.toStdString())) {
                continue;
            }
        }

        // 资源文件带只读属性，目标已存在时先放开权限再覆盖
        const QString tmp = target + ".tmp";
        QFile::setPermissions(tmp, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
        QFile::remove(tmp);
        if (!QFile::copy(resource, tmp)) {
            error = "无法写出内嵌模组临时文件: " + tmp.toStdString();
            return false;
        }

        QFile::setPermissions(tmp, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
        QFile::setPermissions(target, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
        QFile::remove(target);
        if (!QFile::rename(tmp, target)) {
            error = "无法写入内嵌模组: " + target.toStdString();
            QFile::remove(tmp);
            return false;
        }
    }

    Logger::instance().info(kLogModule,
        "依赖模组已就绪: " + std::to_string(files.size()) + " 个（" + modsDir + "）");
    return true;
}

bool RuntimeDeployer::repairAll(std::string& error,
                                const ProgressCallback& onProgress) {
    // 回调可能为空，统一在这里挡住，后面各处只管上报
    auto report = [&onProgress](int percent, const char* stage) {
        if (onProgress) {
            onProgress(percent, stage);
        }
    };

    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());
    if (!QDir().mkpath(root)) {
        error = "无法创建 runtime 目录: " + root.toStdString();
        return false;
    }

    report(0, "校验自带环境");

    const EnvironmentStatus before = verify();
    if (before.allOk()) {
        // 校验通过不代表内嵌包没换过：文件齐全但 zip 已更新时仍要重新释放，
        // 否则升级 exe 后会继续用缺模块的旧运行时。deployOne 内部比对指纹，
        // 一致时直接返回，开销只有一次 SHA-1 计算。
        report(10, "比对运行环境指纹");
        if (!deployOne(root, "jre-17", false, error)) return false;
        report(50, "比对运行环境指纹");
        if (!deployOne(root, "jre-21", false, error)) return false;
        report(100, "准备完成");
        Logger::instance().info(kLogModule, "自带环境校验通过");
        return true;
    }

    Logger::instance().warn(kLogModule,
        "自带环境不完整，开始补全:\n" + before.summary());

    // 校验不通过时该强制重解压；校验通过时也走一次指纹比对，
    // 否则"加载器 jar 缺失"触发本次补全时，新的 JRE 包会被漏掉，
    // 要等下一次启动才升级
    report(5, "释放运行环境 jre-17");
    if (!deployOne(root, "jre-17", !before.jre17Ok, error)) return false;
    report(50, "释放运行环境 jre-21");
    if (!deployOne(root, "jre-21", !before.jre21Ok, error)) return false;
    report(85, "释放 NewFog 加载器");
    // 两个加载器 jar 成对补：只补 loader 会让 Forge 房间在运行期按 L4 崩
    if ((!before.loaderOk || !before.adapterOk) && !ensureLoaderDeployed(error)) return false;

    report(95, "复核自带环境");
    const EnvironmentStatus after = verify();
    if (!after.allOk()) {
        error = "自带环境补全后仍未通过校验：\n" + after.summary();
        return false;
    }

    report(100, "准备完成");
    Logger::instance().info(kLogModule, "自带环境补全完成");
    return true;
}

}  // namespace NewFogL
