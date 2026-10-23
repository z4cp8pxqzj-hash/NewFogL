#pragma once

#include <string>

#include <nlohmann/json.hpp>

#include "fs/FileUtil.h"

/**
 * PendingMod.h - 待下载 Mod 占位文件
 *
 * 文档依据：04 号文档（启动器开发文档）9.4 节
 *
 * 职责：
 *   · 定义占位文件的内容结构
 *   · 写入 / 读取 <jar文件名>.pending
 *
 * 不负责：
 *   · 实际下载（当前版本不联网补齐）
 *   · 界面显示（由 ModManagePage 负责）
 *
 * 依赖：
 *   · FileUtil - 读写文件
 *   · nlohmann-json - 序列化
 *
 * 被依赖：
 *   · PackImporter - 导入时写入
 *   · ModManagePage - 列表里读取并红色显示
 *
 * 说明：
 *   · 扩展名用 .pending，加载器只扫描 .jar，因此不会被误当成模组
 *   · 内容为 UTF-8 JSON，人工打开也能看懂去哪里下载
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {
namespace PendingMod {

constexpr const char* kSuffix   = ".pending";
constexpr const char* kTypeName = "newfogl-pending-mod";

/**
 * 占位文件内容
 */
struct Info {
    std::string displayName;   // 列表里显示的名字
    std::string fileName;      // 真正要放进去的 jar 文件名
    std::string source;        // curseforge / modrinth / nfp
    std::string projectId;     // 项目 ID，可为空
    std::string fileId;        // 文件 ID，可为空
    std::string url;           // 直链，可为空
    std::string pageUrl;       // 浏览器打开的项目页，可为空
    std::string note;          // 说明，如"必装文件""可选文件"
};

/**
 * 判断文件名是否为占位文件
 *
 * @param fileName 仅文件名，不含目录
 * @return 是占位文件返回 true
 */
inline bool isPlaceholderName(const std::string& fileName) {
    const std::string suffix = kSuffix;
    if (fileName.size() <= suffix.size()) return false;
    return fileName.compare(fileName.size() - suffix.size(), suffix.size(), suffix) == 0;
}

/**
 * 取得占位文件路径
 *
 * @param modsDir     实例 mods 目录
 * @param jarFileName 目标 jar 文件名
 * @return 形如 mods\xxx.jar.pending
 */
inline std::string placeholderPath(const std::string& modsDir,
                                   const std::string& jarFileName) {
    return modsDir + "\\" + jarFileName + kSuffix;
}

/**
 * 写入占位文件
 *
 * @param modsDir 实例 mods 目录
 * @param info    占位内容
 * @return 成功返回 true
 *
 * 注意事项：
 *   · 目录不存在时先创建
 *   · 已存在同名占位文件时覆盖，重复导入不会堆积
 */
inline bool write(const std::string& modsDir, const Info& info) {
    if (modsDir.empty() || info.fileName.empty()) return false;
    if (!FileUtil::createDirectories(modsDir)) return false;

    nlohmann::json j;
    j["type"]        = kTypeName;
    j["displayName"] = info.displayName;
    j["fileName"]    = info.fileName;
    j["source"]      = info.source;
    j["projectId"]   = info.projectId;
    j["fileId"]      = info.fileId;
    j["url"]         = info.url;
    j["pageUrl"]     = info.pageUrl;
    j["note"]        = info.note;

    return FileUtil::writeFile(placeholderPath(modsDir, info.fileName), j.dump(4));
}

/**
 * 读取占位文件
 *
 * @param path 占位文件完整路径
 * @param out  读出的内容
 * @return 成功返回 true；类型不符或解析失败返回 false
 */
inline bool read(const std::string& path, Info& out) {
    const std::string content = FileUtil::readFile(path);
    if (content.empty()) return false;

    try {
        const nlohmann::json j = nlohmann::json::parse(content);
        if (j.value("type", std::string()) != std::string(kTypeName)) return false;

        out.displayName = j.value("displayName", std::string());
        out.fileName    = j.value("fileName", std::string());
        out.source      = j.value("source", std::string());
        out.projectId   = j.value("projectId", std::string());
        out.fileId      = j.value("fileId", std::string());
        out.url         = j.value("url", std::string());
        out.pageUrl     = j.value("pageUrl", std::string());
        out.note        = j.value("note", std::string());
    } catch (const std::exception&) {
        return false;
    }
    return !out.fileName.empty();
}

}  // namespace PendingMod
}  // namespace NewFogL
