#include <iostream>

#include "core/Constants.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "fs/HardLink.h"

/**
 * main.cpp - 启动器入口
 *
 * 文档依据：04 号文档（启动器开发文档）13.1 节
 *
 * 职责：
 *   · 程序入口
 *   · 当前阶段：验证 core 层 + fs 层（PathResolver / Logger / FileUtil / HardLink）
 *   · 后续阶段：扩展为完整的 13 阶段启动流程
 *
 * 不负责：
 *   · UI 交互（由 ui 层负责）
 *   · 加载器进程管理（由 process 层负责）
 *   · 实例管理（由 instance 层负责）
 *   · 部署与 Junction（由 fs 层其他类 / 加载器负责）
 *
 * 依赖：
 *   · PathResolver - 路径推导
 *   · Logger - 日志系统
 *   · FileUtil - 文件系统操作
 *   · HardLink - NTFS 硬链接
 *   · Constants - 项目常量
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    /**
     * 验证 FileUtil 的 12 个方法是否全部工作
     *
     * 文档依据：04 号文档 6.1 节
     *
     * @param logsDir 用作沙盒的目录（已存在）
     * @return 全部通过返回 true；任意一项失败返回 false
     *
     * 注意事项：
     *   · 临时函数，仅用于当前阶段的冒烟测试
     *   · FileUtil 正式接入业务后应删除本函数
     *   · 所有临时产物都在 logsDir 内创建并清理
     */
    bool verifyFileUtil(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        // ---- 1. exists / isDirectory ----
        if (!FileUtil::exists(logsDir) || !FileUtil::isDirectory(logsDir)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: logsDir 不是目录");
            ok = false;
        }

        // ---- 2. writeFile + isFile ----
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

        // ---- 3. readFile ----
        std::string readBack = FileUtil::readFile(testFile);
        if (readBack != content) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: readFile 内容不一致");
            ok = false;
        }

        // ---- 4. getFileSize ----
        unsigned long long size = FileUtil::getFileSize(testFile);
        if (size != content.size()) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: getFileSize 期望 "
                + std::to_string(content.size())
                + " 实际 " + std::to_string(size));
            ok = false;
        }

        // ---- 5. listFiles ----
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
                "FileUtil 验证失败: listFiles 未找到测试文件");
            ok = false;
        }

        // ---- 6. copyFile ----
        std::string copyFile = logsDir + "\\fileutil-smoke-copy.txt";
        if (!FileUtil::copyFile(testFile, copyFile)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: copyFile");
            ok = false;
        }
        if (!FileUtil::exists(copyFile)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyFile 后目标不存在");
            ok = false;
        }

        // ---- 7. copyDirectory ----
        std::string srcSub = logsDir + "\\smoke-src";
        std::string dstSub = logsDir + "\\smoke-dst";
        FileUtil::createDirectories(srcSub);
        FileUtil::writeFile(srcSub + "\\a.txt", "a");

        if (!FileUtil::copyDirectory(srcSub, dstSub)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyDirectory");
            ok = false;
        }
        if (!FileUtil::exists(dstSub + "\\a.txt")) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyDirectory 目标内容缺失");
            ok = false;
        }

        // ---- 8. deleteFile ----
        if (!FileUtil::deleteFile(testFile)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: deleteFile");
            ok = false;
        }
        if (!FileUtil::deleteFile(copyFile)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: deleteFile (copy)");
            ok = false;
        }

        // ---- 9. deleteDirectory ----
        if (!FileUtil::deleteDirectory(srcSub)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: deleteDirectory (src)");
            ok = false;
        }
        if (!FileUtil::deleteDirectory(dstSub)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: deleteDirectory (dst)");
            ok = false;
        }

        if (ok) {
            Logger::instance().info("Launcher",
                "FileUtil 12 个方法验证通过");
        }
        return ok;
    }

    /**
     * 验证 HardLink 的核心行为
     *
     * 文档依据：04 号文档 6.2 节
     *
     * @param logsDir 用作沙盒的目录（已存在）
     * @return 全部通过返回 true；任意一项失败返回 false
     *
     * 注意事项：
     *   · 临时函数，仅用于当前阶段的冒烟测试
     *   · 所有临时产物都在 logsDir 内创建并清理
     */
    bool verifyHardLink(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string source = logsDir + "\\hardlink-source.txt";
        std::string link   = logsDir + "\\hardlink-link.txt";
        std::string content = "NewFogL HardLink smoke test";

        // 先确保旧文件不存在（幂等性）
        FileUtil::deleteFile(source);
        FileUtil::deleteFile(link);

        // ---- 1. 创建源文件 ----
        if (!FileUtil::writeFile(source, content)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 无法创建源文件");
            return false;
        }

        // ---- 2. 创建硬链接 ----
        if (!HardLink::createHardLink(source, link)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: createHardLink 返回 false");
            ok = false;
        }

        // ---- 3. 链接应存在，且内容与源相同 ----
        if (!FileUtil::exists(link)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 链接目标不存在");
            ok = false;
        }
        std::string linkContent = FileUtil::readFile(link);
        if (linkContent != content) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 链接内容与源不一致");
            ok = false;
        }

        // ---- 4. 两个文件名应指向同一份数据（同大小）----
        unsigned long long sizeSource = FileUtil::getFileSize(source);
        unsigned long long sizeLink   = FileUtil::getFileSize(link);
        if (sizeSource != sizeLink) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 源与链接大小不一致");
            ok = false;
        }

        // ---- 5. 删除链接，源应仍然存在（硬链接语义：删名不删数据）----
        FileUtil::deleteFile(link);
        if (!FileUtil::exists(source)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 删除链接后源文件也消失了");
            ok = false;
        }

        // ---- 6. 清理源 ----
        FileUtil::deleteFile(source);

        if (ok) {
            Logger::instance().info("Launcher",
                "HardLink 验证通过");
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

    // ============ 推导路径 ============
    std::string logsDir = PathResolver::getLogsDir();
    std::string logPath = logsDir + "\\launcher.log";

    // ============ 递归创建日志目录 ============
    // 文档依据：04 号文档 6.1 节
    if (!FileUtil::createDirectories(logsDir)) {
        std::cerr << "[main] 创建日志目录失败: " << logsDir << std::endl;
        return 1;
    }

    // ============ 初始化日志 ============
    Logger::instance().init(logPath, true);

    Logger::instance().info("Launcher", "NewFogL Launcher v1.0.0 启动");
    Logger::instance().info("Launcher",
        std::string("游戏版本: ") + GAME_VERSION);

    // ============ 打印关键路径 ============
    std::cout << "exe 目录:      " << PathResolver::getExeDir()       << std::endl;
    std::cout << "logs 目录:     " << logsDir                        << std::endl;
    std::cout << "日志文件:      " << logPath                        << std::endl;
    std::cout << "versions 目录: " << PathResolver::getVersionsDir() << std::endl;
    std::cout << "runtime 目录:  " << PathResolver::getRuntimeDir()  << std::endl;

    // ============ 冒烟测试 ============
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

    Logger::instance().close();
    return 0;
}