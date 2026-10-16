#include "fs/FileUtil.h"

#include <filesystem>
#include <fstream>
#include <sstream>

#include "core/Logger.h"

/**
 * FileUtil.cpp - 文件系统基础操作实现
 *
 * 文档依据：04 号文档（启动器开发文档）6.1 节
 *
 * 职责：
 *   · 用 <filesystem> 实现 FileUtil.h 声明的 12 个方法
 *   · 失败时记录 error_code.message() 到 Logger
 *
 * 不负责：
 *   · 业务级路径推导（由 PathResolver 负责）
 *   · 硬链接 / Junction / 文件锁（由 fs 层其他类负责）
 *
 * 依赖：
 *   · FileUtil.h
 *   · Logger
 *   · <filesystem> / <fstream> / <sstream>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    // 日志模块名，对齐 04 号文档 15.1 节
    // fs 属于启动器基础服务，归到 Launcher 模块
    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    // ============ 路径判断 ============

    bool FileUtil::exists(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::exists(std::filesystem::path(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "exists 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return result;
    }

    bool FileUtil::isDirectory(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::is_directory(std::filesystem::path(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "isDirectory 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return result;
    }

    bool FileUtil::isFile(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::is_regular_file(std::filesystem::path(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "isFile 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return result;
    }

    // ============ 目录操作 ============

    bool FileUtil::createDirectories(const std::string& path) {
        std::error_code ec;
        std::filesystem::create_directories(std::filesystem::path(path), ec);
        // create_directories 在目录已存在时返回 false 但不设置 ec，
        // 语义上视为成功（目标状态已达成）
        if (ec) {
            Logger::instance().error(kLogModule,
                "createDirectories 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    bool FileUtil::copyDirectory(const std::string& src, const std::string& dst) {
        std::error_code ec;
        std::filesystem::path srcPath(src);

        if (!std::filesystem::is_directory(srcPath, ec)) {
            Logger::instance().error(kLogModule,
                "copyDirectory 源不是目录: " + src);
            return false;
        }

        std::filesystem::copy(
            srcPath,
            std::filesystem::path(dst),
            std::filesystem::copy_options::recursive
                | std::filesystem::copy_options::overwrite_existing,
            ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "copyDirectory 失败: " + src + " -> " + dst
                + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    bool FileUtil::deleteDirectory(const std::string& path) {
        std::error_code ec;
        std::filesystem::remove_all(std::filesystem::path(path), ec);
        // remove_all 在目录不存在时返回 0 且不设置 ec，视为成功
        if (ec) {
            Logger::instance().error(kLogModule,
                "deleteDirectory 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    // ============ 文件操作 ============

    bool FileUtil::copyFile(const std::string& src, const std::string& dst) {
        std::error_code ec;
        std::filesystem::copy_file(
            std::filesystem::path(src),
            std::filesystem::path(dst),
            std::filesystem::copy_options::overwrite_existing,
            ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "copyFile 失败: " + src + " -> " + dst
                + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    bool FileUtil::deleteFile(const std::string& path) {
        std::error_code ec;
        std::filesystem::remove(std::filesystem::path(path), ec);
        // 文件不存在时 remove 返回 false 但不设置 ec，视为成功
        if (ec) {
            Logger::instance().error(kLogModule,
                "deleteFile 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    std::string FileUtil::readFile(const std::string& path) {
        std::ifstream file(std::filesystem::path(path),
                           std::ios::binary | std::ios::in);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule, "readFile 打开失败: " + path);
            return "";
        }

        std::ostringstream oss;
        oss << file.rdbuf();
        return oss.str();
    }

    bool FileUtil::writeFile(const std::string& path, const std::string& content) {
        std::ofstream file(std::filesystem::path(path),
                           std::ios::binary | std::ios::out | std::ios::trunc);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule, "writeFile 打开失败: " + path);
            return false;
        }

        file.write(content.data(),
                   static_cast<std::streamsize>(content.size()));
        if (!file.good()) {
            Logger::instance().error(kLogModule, "writeFile 写入失败: " + path);
            return false;
        }

        file.close();
        return true;
    }

    // ============ 查询 ============

    std::vector<std::string> FileUtil::listFiles(const std::string& dir) {
        std::vector<std::string> result;
        std::error_code ec;

        std::filesystem::path dirPath(dir);
        if (!std::filesystem::is_directory(dirPath, ec)) {
            if (ec) {
                Logger::instance().error(kLogModule,
                    "listFiles 检查目录失败: " + dir + " (" + ec.message() + ")");
            }
            return result;
        }

        // 权限不足的项跳过，不中断整个枚举
        std::filesystem::directory_iterator it(
            dirPath,
            std::filesystem::directory_options::skip_permission_denied,
            ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "listFiles 打开目录失败: " + dir + " (" + ec.message() + ")");
            return result;
        }

        const std::filesystem::directory_iterator end;
        for (; it != end; it.increment(ec)) {
            if (ec) {
                Logger::instance().error(kLogModule,
                    "listFiles 迭代失败: " + dir + " (" + ec.message() + ")");
                return result;
            }

            std::error_code entryEc;
            if (it->is_regular_file(entryEc) && !entryEc) {
                result.push_back(it->path().string());
            }
        }

        return result;
    }

    unsigned long long FileUtil::getFileSize(const std::string& path) {
        std::error_code ec;
        auto size = std::filesystem::file_size(std::filesystem::path(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "getFileSize 失败: " + path + " (" + ec.message() + ")");
            return 0;
        }
        return static_cast<unsigned long long>(size);
    }

}