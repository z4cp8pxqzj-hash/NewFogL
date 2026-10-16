#include <iostream>
#include <windows.h>

#include "core/Constants.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "fs/HardLink.h"
#include "fs/FileLock.h"

/**
 * main.cpp - 启动器入口
 *
 * 文档依据：04 号文档（启动器开发文档）13.1 节
 *
 * 职责：
 *   · 程序入口
 *   · 当前阶段：验证 core 层 + fs 层
 *   · 后续阶段：扩展为完整的 13 阶段启动流程
 *
 * 不负责：
 *   · UI 交互（由 ui 层负责）
 *   · 加载器进程管理（由 process 层负责）
 *   · 实例管理（由 instance 层负责）
 *
 * 依赖：
 *   · PathResolver / Logger / FileUtil / HardLink / FileLock
 *   · Constants
 *   · <windows.h>（测试 FileLock 时用）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    /**
     * 验证 FileUtil 的 12 个方法
     *
     * 文档依据：04 号文档 6.1 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyFileUtil(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        if (!FileUtil::exists(logsDir) || !FileUtil::isDirectory(logsDir)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: logsDir 不是目录");
            ok = false;
        }

        std::string testFile = logsDir + "\\fileutil-smoke.txt";
        std::string content  = "NewFogL FileUtil smoke test";

        if (!FileUtil::writeFile(testFile, content)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: writeFile");
            ok = false;
        }
        if (!FileUtil::isFile(testFile)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: isFile");
            ok = false;
        }

        if (FileUtil::readFile(testFile) != content) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: readFile");
            ok = false;
        }

        if (FileUtil::getFileSize(testFile) != content.size()) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: getFileSize");
            ok = false;
        }

        std::vector<std::string> files = FileUtil::listFiles(logsDir);
        bool found = false;
        for (const auto& f : files) {
            if (f.find("fileutil-smoke.txt") != std::string::npos) {
                found = true;
                break;
            }
        }
        if (!found) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: listFiles");
            ok = false;
        }

        std::string copyFile = logsDir + "\\fileutil-smoke-copy.txt";
        if (!FileUtil::copyFile(testFile, copyFile)
            || !FileUtil::exists(copyFile)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyFile");
            ok = false;
        }

        std::string srcSub = logsDir + "\\smoke-src";
        std::string dstSub = logsDir + "\\smoke-dst";
        FileUtil::createDirectories(srcSub);
        FileUtil::writeFile(srcSub + "\\a.txt", "a");

        if (!FileUtil::copyDirectory(srcSub, dstSub)
            || !FileUtil::exists(dstSub + "\\a.txt")) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyDirectory");
            ok = false;
        }

        FileUtil::deleteFile(testFile);
        FileUtil::deleteFile(copyFile);
        FileUtil::deleteDirectory(srcSub);
        FileUtil::deleteDirectory(dstSub);

        if (ok) {
            Logger::instance().info("Launcher",
                "FileUtil 12 个方法验证通过");
        }
        return ok;
    }

    /**
     * 验证 HardLink 的创建、读取、删除语义
     *
     * 文档依据：04 号文档 6.2 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyHardLink(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string source  = logsDir + "\\hardlink-source.txt";
        std::string link    = logsDir + "\\hardlink-link.txt";
        std::string content = "NewFogL HardLink smoke test";

        FileUtil::deleteFile(source);
        FileUtil::deleteFile(link);

        if (!FileUtil::writeFile(source, content)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 无法创建源文件");
            return false;
        }

        if (!HardLink::createHardLink(source, link)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: createHardLink");
            ok = false;
        }

        if (!FileUtil::exists(link)
            || FileUtil::readFile(link) != content) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 链接内容不符");
            ok = false;
        }

        if (FileUtil::getFileSize(source) != FileUtil::getFileSize(link)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 源与链接大小不一致");
            ok = false;
        }

        // 删链接，源应仍在（硬链接语义）
        FileUtil::deleteFile(link);
        if (!FileUtil::exists(source)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 删除链接后源也没了");
            ok = false;
        }

        FileUtil::deleteFile(source);

        if (ok) {
            Logger::instance().info("Launcher",
                "HardLink 验证通过");
        }
        return ok;
    }

    /**
     * 验证 FileLock 的占用检测
     *
     * 文档依据：04 号文档 6.4 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 本测试需要自己持有文件句柄，因此 include <windows.h>
     *   · 测试完成后所有临时文件清理干净
     */
    bool verifyFileLock(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string testFile = logsDir + "\\filelock-smoke.txt";
        FileUtil::deleteFile(testFile);

        if (!FileUtil::writeFile(testFile, "lock test")) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 无法创建测试文件");
            return false;
        }

        // ---- 1. 空闲时：isFileLocked 应返回 false ----
        if (FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 空闲文件被误判为占用");
            ok = false;
        }

        // ---- 2. 自己持有共享读句柄，模拟"被别的进程占用" ----
        HANDLE h = CreateFileA(
            testFile.c_str(),
            GENERIC_READ,               // 只要读权限
            FILE_SHARE_READ,            // 允许别人共享读（但没给写权限）
            nullptr,
            OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL,
            nullptr);

        if (h == INVALID_HANDLE_VALUE) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 无法打开测试文件（准备阶段）");
            FileUtil::deleteFile(testFile);
            return false;
        }

        // ---- 3. 占用时：isFileLocked 应返回 true ----
        if (!FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 占用文件未被检测到");
            ok = false;
        }

        // ---- 4. 目录检测：含被占用文件的目录应返回 true ----
        if (!FileLock::isDirectoryLocked(logsDir)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 目录含被占用文件却返回 false");
            ok = false;
        }

        // ---- 5. 释放句柄后再测：应恢复 false ----
        CloseHandle(h);

        if (FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 释放后仍被判为占用");
            ok = false;
        }

        // ---- 6. 清理 ----
        FileUtil::deleteFile(testFile);

        if (ok) {
            Logger::instance().info("Launcher",
                "FileLock 验证通过");
        }
        return ok;
    }

}

/**
 * 程序入口
 *
 * 文档依据：04 号文档 13.1 节 阶段0：初始化
 *
 * @return 0 表示成功；1 表示初始化失败
 */
int main() {
    using namespace NewFogL;

    std::string logsDir = PathResolver::getLogsDir();
    std::string logPath = logsDir + "\\launcher.log";

    if (!FileUtil::createDirectories(logsDir)) {
        std::cerr << "[main] 创建日志目录失败: " << logsDir << std::endl;
        return 1;
    }

    Logger::instance().init(logPath, true);

    Logger::instance().info("Launcher", "NewFogL Launcher v1.0.0 启动");
    Logger::instance().info("Launcher",
        std::string("游戏版本: ") + GAME_VERSION);

    std::cout << "exe 目录:      " << PathResolver::getExeDir()       << std::endl;
    std::cout << "logs 目录:     " << logsDir                        << std::endl;
    std::cout << "日志文件:      " << logPath                        << std::endl;
    std::cout << "versions 目录: " << PathResolver::getVersionsDir() << std::endl;
    std::cout << "runtime 目录:  " << PathResolver::getRuntimeDir()  << std::endl;

    if (verifyFileUtil(logsDir)) {
        std::cout << "FileUtil 验证: 通过" << std::endl;
    } else {
        std::cout << "FileUtil 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyHardLink(logsDir)) {
        std::cout << "HardLink 验证: 通过" << std::endl;
    } else {
        std::cout << "HardLink 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyFileLock(logsDir)) {
        std::cout << "FileLock 验证: 通过" << std::endl;
    } else {
        std::cout << "FileLock 验证: 失败（详见日志）" << std::endl;
    }

    Logger::instance().close();
    return 0;
}