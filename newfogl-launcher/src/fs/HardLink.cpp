#include "fs/HardLink.h"

#include <windows.h>

#include "core/Logger.h"

/**
 * HardLink.cpp - NTFS 硬链接操作实现
 *
 * 文档依据：04 号文档（启动器开发文档）6.2 节
 *
 * 职责：
 *   · 用 CreateHardLinkW 实现 HardLink.h 声明的方法
 *   · 失败时把 GetLastError() 翻译成可读文本写入 Logger
 *
 * 不负责：
 *   · 降级复制（由 FileLinker 负责）
 *
 * 依赖：
 *   · HardLink.h
 *   · Logger
 *   · <windows.h>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 日志模块名，对齐 04 号文档 15.1 节
        // 硬链接属于部署环节，归到 Deploy 模块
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

        /**
         * 把 WinAPI 错误码翻译成中文描述
         *
         * @param code GetLastError() 返回的错误码
         * @return 可读的错误描述
         *
         * 注意事项：
         *   · 只覆盖部署阶段常见的错误码
         *   · 未识别的码返回 "未知错误"
         */
        std::string describeError(DWORD code) {
            switch (code) {
                case ERROR_FILE_NOT_FOUND:
                    return "源文件不存在";
                case ERROR_PATH_NOT_FOUND:
                    return "路径不存在";
                case ERROR_ACCESS_DENIED:
                    return "访问被拒绝（权限不足或文件被占用）";
                case ERROR_ALREADY_EXISTS:
                    return "目标文件已存在";
                case ERROR_NOT_SAME_DEVICE:
                    return "跨盘符（硬链接要求同盘）";
                case ERROR_INVALID_FUNCTION:
                    return "文件系统不支持硬链接（需要 NTFS）";
                case ERROR_TOO_MANY_LINKS:
                    return "该文件已达到硬链接数上限";
                default:
                    return "未知错误 (代码 " + std::to_string(code) + ")";
            }
        }

    }

    bool HardLink::createHardLink(const std::string& source,
                                  const std::string& target) {
        // 注意参数顺序：WinAPI 是 (新链接名, 已存在文件名)
        // 本方法签名是 (source, target)，所以传给 WinAPI 时顺序反着来
        BOOL ok = CreateHardLinkW(
            utf8ToWide(target).c_str(),     // lpFileName         —— 新链接名
            utf8ToWide(source).c_str(),     // lpExistingFileName —— 已存在的源文件
            nullptr);                       // lpSecurityAttributes —— 用默认安全属性

        if (!ok) {
            DWORD err = GetLastError();
            Logger::instance().error(kLogModule,
                "硬链接失败: " + source + " -> " + target
                + " (" + describeError(err) + ")");
            return false;
        }

        Logger::instance().debug(kLogModule,
            "硬链接成功: " + source + " -> " + target);
        return true;
    }

}