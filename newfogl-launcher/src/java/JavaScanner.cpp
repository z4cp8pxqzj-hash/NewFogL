#include "java/JavaScanner.h"

#include <cctype>
#include <set>

#include <windows.h>

#include <QDir>
#include <QFileInfo>
#include <QFileInfoList>
#include <QStandardPaths>
#include <QString>
#include <QStringList>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "process/ProcessLauncher.h"

/**
 * JavaScanner.cpp - 本机 Java 的发现与校验实现
 *
 * 说明：
 *   · 递归最多 5 层，覆盖 Mojang 官方 runtime 的
 *     runtime\<组件>\windows-x64\<组件>\bin 结构
 *   · 跳过重解析点（junction / 符号链接）、system32、
 *     javapath_target_、java8path_target_、javatmp
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

namespace {

constexpr const char* kLogModule = "Java";

// 目录递归深度上限
constexpr int kMaxDepth = 5;

/**
 * 判断路径是否带重解析点属性（junction / 符号链接）
 *
 * @param path 绝对路径
 * @return 是重解析点返回 true
 */
bool isReparsePoint(const QString& path) {
    const DWORD attributes = GetFileAttributesW(
        reinterpret_cast<const wchar_t*>(path.utf16()));
    if (attributes == INVALID_FILE_ATTRIBUTES) return false;
    return (attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
}

/**
 * 判断路径是否属于要排除的干扰位置
 *
 * @param nativePath 已转 native 分隔符的路径
 * @return 需要跳过返回 true
 */
bool isNoisyPath(const QString& nativePath) {
    const QString lower = nativePath.toLower();
    return lower.contains("\\system32\\")
        || lower.contains("javapath_target_")
        || lower.contains("java8path_target_")
        || lower.contains("javatmp");
}

/**
 * 从目录里递归收集 java.exe
 *
 * @param dir   起点目录
 * @param depth 当前深度
 * @param out   输出路径列表
 */
void collectJavas(const QString& dir, int depth, std::vector<std::string>& out) {
    QDir current(dir);

    const QFileInfoList files = current.entryInfoList(
        QStringList() << "java.exe", QDir::Files | QDir::NoSymLinks);
    for (const QFileInfo& file : files) {
        const QString nativePath = QDir::toNativeSeparators(file.absoluteFilePath());
        if (isNoisyPath(nativePath)) continue;
        out.push_back(nativePath.toStdString());
    }

    if (depth >= kMaxDepth) return;

    const QFileInfoList dirs = current.entryInfoList(
        QDir::Dirs | QDir::NoDotAndDotDot | QDir::NoSymLinks);
    for (const QFileInfo& sub : dirs) {
        const QString subPath = sub.absoluteFilePath();
        if (isReparsePoint(subPath)) continue;
        collectJavas(subPath, depth + 1, out);
    }
}

/**
 * 从 -XshowSettings:properties 输出里取某个属性值
 *
 * @param output java 进程输出
 * @param key    属性名，例如 java.version
 * @return 属性值；取不到返回空串
 */
std::string property(const std::string& output, const std::string& key) {
    const std::string prefix = key + " = ";
    const std::size_t pos = output.find(prefix);
    if (pos == std::string::npos) return "";

    const std::size_t begin = pos + prefix.size();
    std::size_t end = output.find_first_of("\r\n", begin);
    if (end == std::string::npos) end = output.size();

    std::string value = output.substr(begin, end - begin);
    while (!value.empty() && (value.front() == ' ' || value.front() == '\t')) {
        value.erase(value.begin());
    }
    while (!value.empty() && (value.back() == ' ' || value.back() == '\t')) {
        value.pop_back();
    }
    return value;
}

/**
 * 从版本字符串取主版本号
 *
 * @param version 形如 17.0.12 或 1.8.0_491
 * @return 主版本号；解析失败返回 0
 */
int majorFromVersion(std::string version) {
    // 1.8.0_491 这类旧写法去掉开头的 1.
    if (version.rfind("1.", 0) == 0) version = version.substr(2);

    std::size_t digits = 0;
    while (digits < version.size() && version[digits] >= '0' && version[digits] <= '9') {
        ++digits;
    }
    if (digits == 0) return 0;

    try {
        return std::stoi(version.substr(0, digits));
    } catch (...) {
        return 0;
    }
}

/**
 * 从 "openjdk version \"17.0.12\"" 这类行里取版本
 *
 * @param lower 已转小写的输出
 * @return 版本字符串；取不到返回空串
 */
std::string quotedVersion(const std::string& lower) {
    const std::string marker = "version \"";
    const std::size_t pos = lower.find(marker);
    if (pos == std::string::npos) return "";

    const std::size_t begin = pos + marker.size();
    const std::size_t end = lower.find('"', begin);
    if (end == std::string::npos) return "";

    return lower.substr(begin, end - begin);
}

} // namespace

std::string JavaInfo::describe() const {
    if (!usable) {
        return folder + "（不可用：" + rejectReason + "）";
    }
    return "Java " + std::to_string(major)
         + (is64Bit ? " 64 位" : " 32 位")
         + " " + exePath;
}

std::vector<std::string> JavaScanner::candidateFolders() {
    QStringList dirs;

    auto add = [&](const QString& path) {
        if (path.trimmed().isEmpty()) return;
        const QString clean = QDir::cleanPath(path);
        if (clean.isEmpty()) return;
        if (dirs.contains(clean, Qt::CaseInsensitive)) return;
        dirs << clean;
    };

    const QString appData         = qEnvironmentVariable("APPDATA");
    const QString localAppData    = qEnvironmentVariable("LOCALAPPDATA");
    const QString profile         = qEnvironmentVariable("USERPROFILE");
    const QString programFiles    = qEnvironmentVariable("ProgramFiles");
    const QString programFilesX86 = qEnvironmentVariable("ProgramFiles(x86)");
    const QString documents =
        QStandardPaths::writableLocation(QStandardPaths::DocumentsLocation);

    // 第三方启动器 / 工具自带的运行时
    add(appData + "/.minecraft/runtime");
    add(appData + "/.hmcl/java");
    add(appData + "/ATLauncher/runtimes/minecraft");
    add(appData + "/ModrinthApp/meta/java_versions");
    add(appData + "/PrismLauncher/java");
    add(profile + "/curseforge/minecraft/Install/runtime");
    add(profile + "/.jdks");
    add(profile + "/.sdkman/candidates/java");
    add(localAppData + "/.ftba/bin/runtime");
    add(localAppData + "/Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/runtime");
    add(programFilesX86 + "/Minecraft Launcher/runtime");
    add(programFilesX86 + "/Minecraft/runtime");
    add(documents + "/Curse/Minecraft/Install/runtime");

    // 常规 JDK 安装目录
    add(programFiles + "/Java");
    add(programFiles + "/Eclipse Adoptium");
    add(programFiles + "/Amazon Corretto");
    add(programFiles + "/Zulu");
    add(programFiles + "/Microsoft");

    // 环境变量
    for (const char* name : {"JDK_HOME", "JAVA_HOME"}) {
        const QString value = qEnvironmentVariable(name);
        for (const QString& part : value.split(';', Qt::SkipEmptyParts)) {
            add(QString(part).trimmed().remove('"'));
        }
    }

    // 自己释放的运行时放最后，优先级最低
    add(QString::fromStdString(PathResolver::getRuntimeDir()));

    std::vector<std::string> result;
    for (const QString& dir : dirs) {
        if (!QDir(dir).exists()) continue;
        result.push_back(QDir::toNativeSeparators(dir).toStdString());
    }

    Logger::instance().debug(kLogModule,
        "Java 候选目录数: " + std::to_string(result.size()));
    return result;
}

JavaInfo JavaScanner::check(const std::string& exePath) {
    JavaInfo info;
    info.exePath = exePath;

    const QString exe = QString::fromStdString(exePath);
    info.folder = QDir::toNativeSeparators(QFileInfo(exe).absolutePath()).toStdString();

    if (!QFileInfo::exists(exe)) {
        info.rejectReason = "文件不存在";
        return info;
    }
    if (QFileInfo(exe).size() <= 0) {
        info.rejectReason = "文件为空";
        return info;
    }

    const std::string cmd = "\"" + exePath + "\" -XshowSettings:properties -version";
    const ProcessResult result = ProcessLauncher::executeAndWait(cmd, "", nullptr);

    std::string lower = result.output;
    for (char& ch : lower) {
        ch = static_cast<char>(::tolower(static_cast<unsigned char>(ch)));
    }

    if (result.exitCode != 0) {
        info.rejectReason = "返回非 0 退出码";
        return info;
    }
    // 老版本 Java 残留的 lib/ext 会让 java 直接拒绝启动
    if (lower.find("/lib/ext exists") != std::string::npos) {
        info.rejectReason = "存在 lib/ext 目录，请先删除后重试";
        return info;
    }
    if (lower.find("a fatal error") != std::string::npos) {
        info.rejectReason = "启动时报致命错误";
        return info;
    }

    std::string version = property(result.output, "java.version");
    if (version.empty()) version = quotedVersion(lower);
    if (version.empty()) {
        info.rejectReason = "读不到版本号";
        return info;
    }

    info.major = majorFromVersion(version);
    if (info.major <= 4 || info.major >= 100) {
        info.rejectReason = "版本号异常: " + version;
        return info;
    }

    info.is64Bit =
        lower.find("64-bit") != std::string::npos
        || lower.find("os.arch = amd64") != std::string::npos
        || lower.find("os.arch = aarch64") != std::string::npos;
    if (!info.is64Bit) {
        info.rejectReason = "32 位 Java 不受支持";
        return info;
    }

    info.encoding = property(result.output, "file.encoding");
    info.usable = true;
    return info;
}

std::vector<JavaInfo> JavaScanner::scan() {
    std::vector<std::string> exePaths;
    for (const std::string& folder : candidateFolders()) {
        collectJavas(QString::fromStdString(folder), 0, exePaths);
    }

    // 去重，避免多个候选目录互相包含时重复跑进程
    std::set<std::string> seen;
    std::vector<JavaInfo> result;
    for (const std::string& exe : exePaths) {
        std::string key = exe;
        for (char& ch : key) {
            ch = static_cast<char>(::tolower(static_cast<unsigned char>(ch)));
        }
        if (!seen.insert(key).second) continue;
        result.push_back(check(exe));
    }

    std::size_t usableCount = 0;
    for (const JavaInfo& info : result) {
        if (info.usable) ++usableCount;
        Logger::instance().debug(kLogModule, info.describe());
    }
    Logger::instance().info(kLogModule,
        "本机 Java 扫描完成：候选 " + std::to_string(result.size())
        + "，可用 " + std::to_string(usableCount));

    return result;
}

}