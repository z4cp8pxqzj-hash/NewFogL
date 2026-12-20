#include "fs/FileUtil.h"

#include <filesystem>
#include <fstream>
#include <sstream>

#include <windows.h>

#include "core/Logger.h"

/**
 * FileUtil.cpp - 文件系统基础操作实现
 *
 * 文档依据：启动器开发文档 6.1 节
 *
 * 职责：
 *   · 用 <filesystem> 实现 FileUtil.h 声明的 12 个方法
 *   · 把项目内的 UTF-8 路径转成宽字符再交给系统接口
 *   · 失败时记录 error_code.message() 到 Logger
 *
 * 不负责：
 *   · 业务级路径推导（由 PathResolver 负责）
 *   · 硬链接 / Junction / 文件锁（由 fs 层其他类负责）
 *
 * 依赖：
 *   · FileUtil.h
 *   · Logger
 *   · <windows.h> - MultiByteToWideChar / WideCharToMultiByte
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

        /**
         * UTF-8 路径转宽字符
         *
         * @param path UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         *
         * 注意事项：
         *   · std::filesystem::path 从窄字符串构造时按系统 ANSI 代码页解释，
         *     不是 UTF-8；中文目录必须先转宽字符，否则会得到乱码路径
         */
        std::wstring utf8ToWide(const std::string& path) {
            if (path.empty()) return L"";

            const int size = MultiByteToWideChar(
                CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                                result.data(), size);
            return result;
        }

        /**
         * 宽字符路径转 UTF-8
         *
         * @param path 宽字符路径
         * @return UTF-8 编码的路径；失败返回空串
         *
         * 注意事项：
         *   · path::string() 在 Windows 上按系统 ANSI 输出，
         *     直接交给 Qt 的 fromStdString 会乱码，必须显式转 UTF-8
         */
        std::string wideToUtf8(const std::wstring& path) {
            if (path.empty()) return "";

            const int size = WideCharToMultiByte(
                CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                nullptr, 0, nullptr, nullptr);
            if (size <= 0) return "";

            std::string result(static_cast<size_t>(size), '\0');
            WideCharToMultiByte(CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                                result.data(), size, nullptr, nullptr);
            return result;
        }

        /**
         * UTF-8 路径转 std::filesystem::path
         *
         * @param path UTF-8 编码的路径
         * @return 可安全操作中文路径的对象
         */
        std::filesystem::path toPath(const std::string& path) {
            return std::filesystem::path(utf8ToWide(path));
        }
    }

    // ============ 路径判断 ============

    bool FileUtil::exists(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::exists(toPath(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "exists 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return result;
    }

    bool FileUtil::isDirectory(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::is_directory(toPath(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "isDirectory 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return result;
    }

    bool FileUtil::isFile(const std::string& path) {
        std::error_code ec;
        bool result = std::filesystem::is_regular_file(toPath(path), ec);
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
        std::filesystem::create_directories(toPath(path), ec);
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
        const std::filesystem::path srcPath = toPath(src);

        if (!std::filesystem::is_directory(srcPath, ec)) {
            Logger::instance().error(kLogModule,
                "copyDirectory 源不是目录: " + src);
            return false;
        }

        std::filesystem::copy(
            srcPath,
            toPath(dst),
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
        std::filesystem::remove_all(toPath(path), ec);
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
            toPath(src),
            toPath(dst),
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
        std::filesystem::remove(toPath(path), ec);
        // 文件不存在时 remove 返回 false 但不设置 ec，视为成功
        if (ec) {
            Logger::instance().error(kLogModule,
                "deleteFile 失败: " + path + " (" + ec.message() + ")");
            return false;
        }
        return true;
    }

    std::string FileUtil::readFile(const std::string& path) {
        std::ifstream file(toPath(path),
                           std::ios::binary | std::ios::in);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule, "readFile 打开失败: " + path);
            return "";
        }

        std::ostringstream oss;
        oss << file.rdbuf();
        return oss.str();
    }

    std::string FileUtil::readFileTail(const std::string& path,
                                       unsigned long long maxBytes) {
        std::error_code ec;
        const std::filesystem::path p = toPath(path);
        const auto size = std::filesystem::file_size(p, ec);
        if (ec) {
            // 大小查询失败（文件不存在等）：退回整读，保持原有错误口径
            return readFile(path);
        }
        if (size <= maxBytes) {
            return readFile(path);
        }

        std::ifstream file(p,
                           std::ios::binary | std::ios::in);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule, "readFileTail 打开失败: " + path);
            return "";
        }

        file.seekg(static_cast<std::streamoff>(size - maxBytes),
                   std::ios::beg);
        std::string content;
        content.resize(maxBytes);
        file.read(content.data(),
                  static_cast<std::streamsize>(maxBytes));
        content.resize(static_cast<size_t>(file.gcount()));
        return content;
    }

    bool FileUtil::writeFile(const std::string& path, const std::string& content) {
        // M09-003 修复：截断直写改为"临时文件 + 原子替换"——写一半
        // 崩溃/断电时不再留下截断的目标文件（docs/12 B3 口径）。
        // 临时文件与目标同目录，保证同卷 rename 可原子完成
        std::error_code ec;
        const std::filesystem::path target = toPath(path);
        const std::filesystem::path tmp = target.parent_path()
            / (target.filename().wstring() + L".nfwtmp");

        std::ofstream file(tmp,
                           std::ios::binary | std::ios::out | std::ios::trunc);
        if (!file.is_open()) {
            Logger::instance().error(kLogModule, "writeFile 打开失败: " + path);
            return false;
        }

        file.write(content.data(),
                   static_cast<std::streamsize>(content.size()));
        if (!file.good()) {
            file.close();
            std::filesystem::remove(tmp, ec);
            Logger::instance().error(kLogModule, "writeFile 写入失败: " + path);
            return false;
        }
        file.close();
        if (!file.good()) {
            std::filesystem::remove(tmp, ec);
            Logger::instance().error(kLogModule, "writeFile 落盘失败: " + path);
            return false;
        }

        if (!MoveFileExW(tmp.c_str(), target.c_str(), MOVEFILE_REPLACE_EXISTING)) {
            std::filesystem::remove(tmp, ec);
            Logger::instance().error(kLogModule,
                "writeFile 原子替换失败（GetLastError="
                + std::to_string(GetLastError()) + "）: " + path);
            return false;
        }
        return true;
    }

    // ============ 查询 ============

    std::vector<std::string> FileUtil::listFiles(const std::string& dir) {
        std::vector<std::string> result;
        std::error_code ec;

        const std::filesystem::path dirPath = toPath(dir);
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
                // path::string() 输出的是系统 ANSI 字节，
                // 转成 UTF-8 才能被 QString::fromStdString 正确显示
                result.push_back(wideToUtf8(it->path().wstring()));
            }
        }

        return result;
    }

    unsigned long long FileUtil::getFileSize(const std::string& path) {
        std::error_code ec;
        auto size = std::filesystem::file_size(toPath(path), ec);
        if (ec) {
            Logger::instance().error(kLogModule,
                "getFileSize 失败: " + path + " (" + ec.message() + ")");
            return 0;
        }
        return static_cast<unsigned long long>(size);
    }

}
