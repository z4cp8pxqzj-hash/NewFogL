#include "core/RuntimeDeployer.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QString>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "process/ProcessLauncher.h"

/**
 * RuntimeDeployer.cpp - 内置运行环境释放实现
 *
 * 说明：
 *   · 资源以 qrc 形式挂在 :/runtime/<name>.zip
 *   · 解压交给 tar.exe（Windows 10 自带，且支持 zip）
 *   · 版本更新时只需换压缩包，部署逻辑按 java.exe 是否存在判定
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

namespace {

constexpr const char* kLogModule = "Runtime";

/**
 * 判断目录里是否已有可用的 java.exe
 */
bool hasJavaExe(const QString& dir) {
    return QFileInfo::exists(dir + "/bin/java.exe");
}

/**
 * 释放单个运行环境
 *
 * @param runtimeRoot runtime 目录
 * @param name        jre-17 / jre-21
 * @param error       失败原因
 * @return 成功返回 true
 */
bool deployOne(const QString& runtimeRoot, const QString& name, std::string& error) {
    const QString target = runtimeRoot + "/" + name;
    if (hasJavaExe(target)) {
        Logger::instance().info(kLogModule,
            (name + " 已存在，跳过释放").toStdString());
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

    QFile::remove(tmpZip);
    if (!QFile::copy(resource, tmpZip)) {
        error = "无法写出临时压缩包: " + tmpZip.toStdString();
        QDir(tmpDir).removeRecursively();
        return false;
    }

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

    if (result.exitCode != 0 || !hasJavaExe(tmpDir)) {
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

bool RuntimeDeployer::ensureDeployed(std::string& error) {
    const QString root = QString::fromStdString(PathResolver::getRuntimeDir());
    if (!QDir().mkpath(root)) {
        error = "无法创建 runtime 目录: " + root.toStdString();
        return false;
    }

    if (!deployOne(root, "jre-17", error)) return false;
    if (!deployOne(root, "jre-21", error)) return false;
    return true;
}

}  // namespace NewFogL
