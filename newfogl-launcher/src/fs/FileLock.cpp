#include "fs/FileLock.h"

#include <windows.h>

#include "core/Logger.h"
#include "fs/FileUtil.h"

/**
 * FileLock.cpp - 文件占用检测实现
 *
 * 文档依据：04 号文档（启动器开发文档）6.4 节
 *
 * 职责：
 *   · 用 CreateFileW 独占模式实现占用检测
 *   · 区分"被占用"和"不存在"两种打不开的原因
 *
 * 不负责：
 *   · 强制解锁（由 ProcessKiller 负责）
 *
 * 依赖：
 *   · FileLock.h
 *   · FileUtil（isDirectoryLocked 遍历目录时用）
 *   · Logger
 *   · <windows.h>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 日志模块名，对齐 04 号文档 15.1 节
        // 文件占用检测用于部署环节，归到 Deploy 模块
        constexpr const char* kLogModule = "Deploy";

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

    }

    bool FileLock::isFileLocked(const std::string& path) {
        // 独占模式打开：dwShareMode = 0
        // 意味着"我不允许任何人（包括我自己）共享访问这个文件"
        // 如果文件已被别的进程以任何方式打开，这一步就会失败
        const std::wstring widePath = utf8ToWide(path);
        HANDLE h = CreateFileW(
            widePath.c_str(),
            GENERIC_READ | GENERIC_WRITE,  // 请求读写权限
            0,                             // dwShareMode = 0：独占
            nullptr,                       // 默认安全属性
            OPEN_EXISTING,                 // 只打开已存在的文件
            FILE_ATTRIBUTE_NORMAL,
            nullptr);

        if (h == INVALID_HANDLE_VALUE) {
            DWORD err = GetLastError();

            // 文件不存在不算"被占用"
            if (err == ERROR_FILE_NOT_FOUND || err == ERROR_PATH_NOT_FOUND) {
                return false;
            }

            // 其他原因（共享冲突、权限不足、只读属性等）一律视为"不可用"
            // 保守策略：宁可让调用方停下来处理，也不要冒险往下走
            Logger::instance().debug(kLogModule,
                "文件被占用或不可访问: " + path
                + " (代码 " + std::to_string(err) + ")");
            return true;
        }

        // 打开成功 → 没有其他进程占用 → 立刻关闭句柄
        CloseHandle(h);
        return false;
    }

    bool FileLock::isDirectoryLocked(const std::string& dir) {
        std::vector<std::string> files = FileUtil::listFiles(dir);

        for (const auto& file : files) {
            if (isFileLocked(file)) {
                Logger::instance().debug(kLogModule,
                    "目录中存在被占用的文件: " + file);
                return true;
            }
        }
        return false;
    }

}