#include "instance/JunctionSync.h"

#include <cctype>
#include <set>

#include <windows.h>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "fs/Junction.h"
#include "instance/InstanceManager.h"

/**
 * JunctionSync.cpp - 实例目录 Junction 同步实现
 *
 * 文档依据：04 号文档（启动器开发文档）12.3 节
 *
 * 职责：
 *   · 遍历标准目录，建立 Junction
 *   · 迁移旧数据，处理错误指向
 *
 * 依赖：
 *   · JunctionSync.h
 *   · PathResolver / FileUtil / Junction / Logger
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Instance";

        /**
         * UTF-8 路径转宽字符路径
         *
         * @param str UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         */
        std::wstring utf8ToWide(const std::string& str) {
            if (str.empty()) return L"";
            const int size = MultiByteToWideChar(
                CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                                result.data(), size);
            return result;
        }

        /**
         * 宽字符路径转 UTF-8
         *
         * @param str 宽字符字符串
         * @return UTF-8 字符串；失败返回空串
         */
        std::string wideToUtf8(const std::wstring& str) {
            if (str.empty()) return std::string();
            const int size = WideCharToMultiByte(
                CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                nullptr, 0, nullptr, nullptr);
            if (size <= 0) return std::string();

            std::string result(static_cast<size_t>(size), '\0');
            WideCharToMultiByte(CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                                result.data(), size, nullptr, nullptr);
            return result;
        }

        /**
         * 不参与同步的目录名
         *
         * 这些是运行期产物或内部缓存，不是玩家数据
         */
        const char* const kReservedDirs[] = {
            ".fabric",
            "natives",
            "mods-deployed"
        };

        /**
         * 判断目录名是否跳过同步
         *
         * @param name 目录名
         * @return 跳过返回 true
         */
        bool isReserved(const std::string& name) {
            if (name.empty()) return true;
            // 隐藏目录一律跳过（.fabric、.git 等）
            if (name.front() == '.') return true;
            for (const char* reserved : kReservedDirs) {
                if (name == reserved) return true;
            }
            return false;
        }

        /**
         * 列出目录下的直接子目录
         *
         * @param dir 目录路径
         * @return 子目录名列表；目录不存在时返回空
         */
        std::vector<std::string> listSubDirs(const std::string& dir) {
            std::vector<std::string> result;
            const std::wstring pattern = utf8ToWide(dir) + L"\\*";

            WIN32_FIND_DATAW data;
            HANDLE handle = FindFirstFileW(pattern.c_str(), &data);
            if (handle == INVALID_HANDLE_VALUE) return result;

            do {
                if (!(data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)) continue;
                if (wcscmp(data.cFileName, L".") == 0
                        || wcscmp(data.cFileName, L"..") == 0) {
                    continue;
                }
                result.push_back(wideToUtf8(data.cFileName));
            } while (FindNextFileW(handle, &data));

            FindClose(handle);
            return result;
        }
    }

    // 文档依据：01 架构文档 1.1 节
    const std::vector<std::string> JunctionSync::ESSENTIAL_DIRS = {
        "mods",
        "config",
        "defaultconfigs",
        "saves",
        "resourcepacks",
        "shaderpacks",
        "screenshots",
        "logs",
        "crash-reports"
    };

    bool JunctionSync::syncAll(const std::string& instanceName) {
        if (instanceName.empty()) {
            Logger::instance().error(kLogModule,
                "JunctionSync 实例名为空");
            return false;
        }

        bool ok = true;
        for (const auto& dirName : ESSENTIAL_DIRS) {
            if (!syncDirectory(instanceName, dirName)) {
                ok = false;
            }
        }

        // mod 自己创建的目录不写死名单，按实际出现情况接管
        for (const auto& dirName : discoverExtraDirs(instanceName)) {
            if (!syncDirectory(instanceName, dirName)) {
                ok = false;
            }
        }

        if (ok) {
            Logger::instance().info(kLogModule,
                "实例 Junction 同步完成: " + instanceName);
        } else {
            Logger::instance().warn(kLogModule,
                "实例 Junction 同步部分失败: " + instanceName);
        }
        return ok;
    }

    std::vector<std::string> JunctionSync::discoverExtraDirs(const std::string& instanceName) {
        std::set<std::string> names;

        // 游戏目录里已经落地的目录（含 mod 自建、尚未同步的）
        for (const auto& name : listSubDirs(PathResolver::getInstanceDir(instanceName))) {
            if (!isReserved(name)) names.insert(name);
        }

        // 缓存里已经存在的目录（含导出/导入后新增的）
        for (const auto& name : listSubDirs(PathResolver::getInstanceCacheDir(instanceName))) {
            if (!isReserved(name)) names.insert(name);
        }

        std::vector<std::string> extra;
        for (const auto& name : names) {
            bool essential = false;
            for (const auto& fixed : ESSENTIAL_DIRS) {
                if (name == fixed) {
                    essential = true;
                    break;
                }
            }
            if (!essential) extra.push_back(name);
        }
        return extra;
    }

    bool JunctionSync::syncDirectory(const std::string& instanceName,
                                     const std::string& dirName) {
        // 真实存放地（源）：NewFogL\cache\{name}\{dir}
        std::string cacheDir = PathResolver::getInstanceCacheDir(instanceName);
        std::string sourceDir = cacheDir + "\\" + dirName;

        // mods 是唯一的例外：游戏读的是加载器自己的部署区。
        // 若仍指向 cache\{name}\mods 这个空目录，部署区里的 jar 永远到不了游戏，
        // Fabric / Forge / NeoForge 都只会看到一份空列表
        if (dirName == "mods") {
            std::string loader = InstanceManager::load(instanceName).loader;
            for (char& c : loader) {
                c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
            }
            if (loader != "fabric" && loader != "forge" && loader != "neoforge") {
                loader = "newfog";
            }
            sourceDir = cacheDir + "\\mods-deployed\\" + loader;
        }

        // 游戏读取地（目标）：versions\{name}\{dir}
        std::string targetDir = PathResolver::getInstanceDir(instanceName)
                              + "\\" + dirName;

        // ---- 1. 确保源目录存在 ----
        if (!FileUtil::createDirectories(sourceDir)) {
            Logger::instance().error(kLogModule,
                "创建源目录失败: " + sourceDir);
            return false;
        }

        // ---- 2. 检查目标目录状态 ----
        // 注意：悬空的 Junction（指回已改名/已删除的旧缓存）用文件系统 API 判断
        // "存在"会返回 false，因此必须先按 reparse point 判断，否则会漏掉重建，
        // 最后在创建时撞上"目标路径已存在"
        if (Junction::isJunction(targetDir)) {
            if (Junction::isJunctionPointingTo(targetDir, sourceDir)) {
                // 指向正确，跳过
                return true;
            }

            // 指向错误或目标已不存在，拆了重建
            Logger::instance().debug(kLogModule,
                "Junction 指向错误或目标缺失，正在重建: " + targetDir);
            RemoveDirectoryW(utf8ToWide(targetDir).c_str());
        } else if (FileUtil::exists(targetDir)) {
            if (FileUtil::isDirectory(targetDir)) {
                // 是个真实的普通目录（包含老数据）
                Logger::instance().info(kLogModule,
                    "检测到普通目录，正在迁移数据: " + targetDir);

                // mods 的老数据不能迁进部署区：那里每次启动都会被清空，
                // 迁过去等于直接删掉。改迁到 mod 源目录，下一轮扫描会正常部署
                const std::string migrateDir = (dirName == "mods")
                    ? PathResolver::getInstanceModsDir(instanceName)
                    : sourceDir;

                // 把旧目录里的东西复制到源目录
                if (!FileUtil::copyDirectory(targetDir, migrateDir)) {
                    Logger::instance().error(kLogModule,
                        "数据迁移失败，跳过此目录: " + targetDir);
                    return false;
                }

                // 删掉旧目录
                if (!FileUtil::deleteDirectory(targetDir)) {
                    Logger::instance().error(kLogModule,
                        "清理旧目录失败: " + targetDir);
                    return false;
                }
            }
        }

        // ---- 3. 创建 Junction ----
        if (!Junction::createJunction(targetDir, sourceDir)) {
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: " + targetDir);
            return false;
        }

        return true;
    }

}