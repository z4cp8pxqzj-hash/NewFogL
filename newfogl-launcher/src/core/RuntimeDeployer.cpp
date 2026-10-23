#include "core/RuntimeDeployer.h"

#include <QByteArray>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QString>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/Sha1.h"
#include "process/ProcessLauncher.h"

/**
 * RuntimeDeployer.cpp - 内置资源释放与校验实现
 *
 * 说明：
 *   · 资源以 qrc 形式挂在 :/runtime/<name>.zip 与 :/loader/newfog-loader.jar
 *   · 解压交给 tar.exe（Windows 10 自带，且支持 zip）
 *   · 校验 JRE 时真的跑一次 java -version，能发现"文件在但不可运行"的情况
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
 * @param dir JRE 根目录
 * @return 关键文件和 java -version 都正常返回 true
 */
bool jreUsable(const QString& dir) {
    const QString javaExe = dir + "/bin/java.exe";
    if (!QFileInfo::exists(javaExe)) return false;
    if (QFileInfo(javaExe).size() <= 0) return false;
    if (!QFileInfo::exists(dir + "/bin/server/jvm.dll")) return false;
    if (!QFileInfo::exists(dir + "/lib/modules")) return false;

    // java -version 输出到 stderr，这里只关心退出码
    const std::string cmd = "\"" + javaExe.toStdString() + "\" -version";
    const ProcessResult result = ProcessLauncher::executeAndWait(cmd, "", nullptr);
    return result.exitCode == 0;
}

/**
 * 读取内嵌加载器 jar 的 SHA-1
 *
 * @return SHA-1；未内嵌或读取失败返回空串
 */
std::string embeddedLoaderSha() {
    const QString resource = ":/loader/newfog-loader.jar";
    if (!QFileInfo::exists(resource)) return "";

    QFile file(resource);
    if (!file.open(QIODevice::ReadOnly)) return "";

    const QByteArray bytes = file.readAll();
    file.close();
    return Sha1::ofBytes(bytes.constData(),
                         static_cast<std::size_t>(bytes.size()));
}

/**
 * 校验加载器 jar
 *
 * @return 与内嵌版本一致（或开发期未内嵌）返回 true
 */
bool loaderUsable() {
    const std::string expected = embeddedLoaderSha();
    if (expected.empty()) return true;   // 未内嵌，交给外部 jar

    const QString target = QString::fromStdString(PathResolver::getNewFogLDir())
                         + "/core/newfog-loader.jar";
    if (!QFileInfo::exists(target)) return false;

    return Sha1::ofFile(target.toStdString()) == expected;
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
    if (!force && jreUsable(target)) {
        Logger::instance().info(kLogModule,
            (name + " 已存在且校验通过，跳过释放").toStdString());
        return true;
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

    if (result.exitCode != 0 || !jreUsable(tmpDir)) {
        error = "释放 " + name.toStdString() + " 失败，请检查磁盘空间";
        QDir(tmpDir).removeRecursively();
        return false;
    }

    // 半成品目录先清掉，再整体改名，避免残留旧文件
    if (QDir(target).exists()) QDir(target).removeRecursively();
    if (!QDir().rename(tmpDir, target)) {
        error = "无法重命名 " + tmpDir.toStdString() + " 为 " + target.toStdString();
        QDir(tmpDir).removeRecursively();
        return false;
    }

    Logger::instance().info(kLogModule,
        (name + " 释放完成").toStdString());
    return true;
}

}  // namespace

std::string EnvironmentStatus::summary() const {
    if (allOk()) return "自带环境完整";

    std::string text;
    if (!jre17Ok) text += "· JRE 17 缺失或无法运行\n";
    if (!jre21Ok) text += "· JRE 21 缺失或无法运行\n";
    if (!loaderOk) text += "· 加载器 jar 缺失或与内置版本不一致\n";

    if (!text.empty() && text.back() == '\n') text.pop_back();
    return text;
}

EnvironmentStatus RuntimeDeployer::verify() {
    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());

    EnvironmentStatus status;
    status.jre17Ok  = jreUsable(root + "/jre-17");
    status.jre21Ok  = jreUsable(root + "/jre-21");
    status.loaderOk = loaderUsable();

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

bool RuntimeDeployer::ensureLoaderDeployed(std::string& error) {
    const QString resource = ":/loader/newfog-loader.jar";
    if (!QFileInfo::exists(resource)) {
        Logger::instance().warn(kLogModule,
            "未内置加载器 jar，跳过释放（开发期请直接放置 NewFogL\\core\\newfog-loader.jar）");
        return true;
    }

    const QString coreDir =
        QString::fromStdString(PathResolver::getNewFogLDir()) + "/core";
    const QString target = coreDir + "/newfog-loader.jar";

    // 读一遍内嵌内容，既用于比对也用于确认真实存在
    QFile embedded(resource);
    if (!embedded.open(QIODevice::ReadOnly)) {
        error = "无法读取内置加载器 jar";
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
        error = "无法创建加载器目录: " + coreDir.toStdString();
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
        error = "无法写入加载器: " + target.toStdString();
        QFile::remove(tmp);
        return false;
    }

    Logger::instance().info(kLogModule,
        ("加载器 jar 已释放: " + target.toStdString()));
    return true;
}

bool RuntimeDeployer::repairAll(std::string& error) {
    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());
    if (!QDir().mkpath(root)) {
        error = "无法创建 runtime 目录: " + root.toStdString();
        return false;
    }

    const EnvironmentStatus before = verify();
    if (before.allOk()) {
        Logger::instance().info(kLogModule, "自带环境校验通过");
        return true;
    }

    Logger::instance().warn(kLogModule,
        "自带环境不完整，开始补全:\n" + before.summary());

    if (!before.jre17Ok && !deployOne(root, "jre-17", true, error)) return false;
    if (!before.jre21Ok && !deployOne(root, "jre-21", true, error)) return false;
    if (!before.loaderOk && !ensureLoaderDeployed(error)) return false;

    const EnvironmentStatus after = verify();
    if (!after.allOk()) {
        error = "自带环境补全后仍未通过校验：\n" + after.summary();
        return false;
    }

    Logger::instance().info(kLogModule, "自带环境补全完成");
    return true;
}

}  // namespace NewFogL
