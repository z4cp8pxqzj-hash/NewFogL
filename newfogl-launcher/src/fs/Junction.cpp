#include "fs/Junction.h"

#include <windows.h>

#include <cstring>

#include "core/Logger.h"

// <windows.h>（用户态）不包含 REPARSE_DATA_BUFFER，它属于 DDK（ntifs.h）。
// 这里按微软官方定义手动补上，用户态程序不能直接 include ntifs.h。
// 参考：https://learn.microsoft.com/en-us/windows-hardware/drivers/ddi/ntifs/ns-ntifs-_reparse_data_buffer
typedef struct _REPARSE_DATA_BUFFER {
    ULONG  ReparseTag;
    USHORT ReparseDataLength;
    USHORT Reserved;
    union {
        struct {
            USHORT SubstituteNameOffset;
            USHORT SubstituteNameLength;
            USHORT PrintNameOffset;
            USHORT PrintNameLength;
            ULONG  Flags;
            WCHAR  PathBuffer[1];
        } SymbolicLinkReparseBuffer;
        struct {
            USHORT SubstituteNameOffset;
            USHORT SubstituteNameLength;
            USHORT PrintNameOffset;
            USHORT PrintNameLength;
            WCHAR  PathBuffer[1];
        } MountPointReparseBuffer;
        struct {
            UCHAR DataBuffer[1];
        } GenericReparseBuffer;
    } DUMMYUNIONNAME;
} REPARSE_DATA_BUFFER, *PREPARSE_DATA_BUFFER;

/**
 * Junction.cpp - NTFS 目录链接操作实现
 *
 * 文档依据：04 号文档（启动器开发文档）6.3 节
 *
 * 职责：
 *   · 用 FSCTL_SET_REPARSE_POINT 创建 Junction
 *   · 用 GetFileAttributesW 快速判断 reparse point
 *   · 用 DeviceIoControl + FSCTL_GET_REPARSE_POINT 读取 Junction 目标
 *
 * 不负责：
 *   · 目录同步逻辑（由 JunctionSync 负责）
 *
 * 依赖：
 *   · Junction.h
 *   · Logger
 *   · <windows.h> / <cstring>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 日志模块名，对齐 04 号文档 15.1 节
        // Junction 属于部署环节，归到 Deploy 模块
        constexpr const char* kLogModule = "Deploy";

        // Junction 的 SubstituteName 带 \??\ 前缀（NT 命名空间）
        constexpr const wchar_t* kDevicePrefix = L"\\??\\";

        /**
         * 取路径的规范绝对形态（M09-022）
         *
         * 优先 GetFinalPathNameByHandleW（FILE_NAME_NORMALIZED 能解析
         * 8.3 短名、统一大小写基准备），目录被占用时用只读探测；
         * 打不开时退化为字符串级规范化（剥 \\?\ 前缀与尾部反斜杠）
         *
         * @param utf8Path UTF-8 路径
         * @return 用于不区分大小写比较的宽字符路径
         */
        std::wstring normalizeForCompare(const std::string& utf8Path) {
            std::wstring w = utf8ToWide(utf8Path);
            while (w.size() > 3 && w.back() == L'\\') {
                w.pop_back();
            }

            HANDLE h = CreateFileW(
                w.c_str(), 0,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                nullptr, OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS, nullptr);
            if (h != INVALID_HANDLE_VALUE) {
                wchar_t finalBuf[1024] = {};
                const DWORD len = GetFinalPathNameByHandleW(
                    h, finalBuf, 1024, FILE_NAME_NORMALIZED);
                CloseHandle(h);
                if (len > 0 && len < 1024) {
                    std::wstring finalPath(finalBuf, len);
                    if (finalPath.rfind(L"\\\\?\\", 0) == 0) {
                        finalPath = finalPath.substr(4);
                    }
                    while (finalPath.size() > 3 && finalPath.back() == L'\\') {
                        finalPath.pop_back();
                    }
                    return finalPath;
                }
            }
            return w;
        }

        /**
         * 把宽字符串转成 UTF-8 std::string
         *
         * @param wstr 宽字符串
         * @return UTF-8 编码的字符串；失败返回空串
         */
        std::string wideToUtf8(const std::wstring& wstr) {
            if (wstr.empty()) return "";

            int size = WideCharToMultiByte(
                CP_UTF8, 0,
                wstr.c_str(), static_cast<int>(wstr.size()),
                nullptr, 0,
                nullptr, nullptr);
            if (size <= 0) return "";

            std::string result(static_cast<size_t>(size), '\0');
            WideCharToMultiByte(
                CP_UTF8, 0,
                wstr.c_str(), static_cast<int>(wstr.size()),
                result.data(), size,
                nullptr, nullptr);
            return result;
        }

        /**
         * 把 UTF-8 std::string 转成宽字符串
         *
         * @param str UTF-8 字符串
         * @return 宽字符串；失败返回空串
         */
        std::wstring utf8ToWide(const std::string& str) {
            if (str.empty()) return L"";

            int size = MultiByteToWideChar(
                CP_UTF8, 0,
                str.c_str(), static_cast<int>(str.size()),
                nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(
                CP_UTF8, 0,
                str.c_str(), static_cast<int>(str.size()),
                result.data(), size);
            return result;
        }

        /**
         * 把路径转成绝对路径的宽字符串
         *
         * @param path 可能为相对路径的 UTF-8 路径
         * @return 绝对路径宽字符串；失败时返回转换后的原始路径
         *
         * 注意事项：
         *   · Junction 的 SubstituteName 必须是绝对路径
         */
        std::wstring toAbsoluteWide(const std::string& path) {
            const std::wstring widePath = utf8ToWide(path);
            if (widePath.empty()) return L"";

            wchar_t buf[MAX_PATH] = {};
            const DWORD len = GetFullPathNameW(widePath.c_str(), MAX_PATH, buf, nullptr);
            if (len == 0 || len >= MAX_PATH) {
                return widePath;
            }
            return std::wstring(buf, len);
        }

    }

    bool Junction::createJunction(const std::string& target,
                                  const std::string& source) {
        // ---- 1. source 必须存在且是目录 ----
        DWORD srcAttr = GetFileAttributesW(utf8ToWide(source).c_str());
        if (srcAttr == INVALID_FILE_ATTRIBUTES
            || (srcAttr & FILE_ATTRIBUTE_DIRECTORY) == 0) {
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: 源目录不存在或不是目录: " + source);
            return false;
        }

        // ---- 2. target 必须不存在 ----
        DWORD dstAttr = GetFileAttributesW(utf8ToWide(target).c_str());
        if (dstAttr != INVALID_FILE_ATTRIBUTES) {
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: 目标路径已存在: " + target);
            return false;
        }

        // ---- 3. 在 target 位置创建一个空目录 ----
        //    Junction 的实现方式就是：先有一个空目录，再给它挂上 reparse point
        if (!CreateDirectoryW(utf8ToWide(target).c_str(), nullptr)) {
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: 无法创建占位目录: " + target
                + " (代码 " + std::to_string(GetLastError()) + ")");
            return false;
        }

        // ---- 4. 打开这个空目录 ----
        //    FILE_FLAG_BACKUP_SEMANTICS: 允许打开目录
        HANDLE h = CreateFileW(
            utf8ToWide(target).c_str(),
            GENERIC_WRITE,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            nullptr,
            OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS,
            nullptr);

        if (h == INVALID_HANDLE_VALUE) {
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: 无法打开占位目录: " + target
                + " (代码 " + std::to_string(GetLastError()) + ")");
            RemoveDirectoryW(utf8ToWide(target).c_str());
            return false;
        }

        // ---- 5. 准备 SubstituteName（必须是 NT 命名空间下的绝对路径）----
        std::wstring substituteName = std::wstring(kDevicePrefix)
                                    + toAbsoluteWide(source);
        // PrintName：供人查看的显示名，也用绝对路径
        std::wstring printName = toAbsoluteWide(source);

        const size_t substituteBytes = substituteName.size() * sizeof(wchar_t);
        const size_t printBytes      = printName.size() * sizeof(wchar_t);

        // PathBuffer 布局： SubstituteName + L'\0' + PrintName + L'\0'
        const size_t pathBufferBytes =
            substituteBytes + sizeof(wchar_t)
          + printBytes      + sizeof(wchar_t);

        // ReparseDataLength 从 MountPointReparseBuffer 结构体首地址开始算：
        //   4 个 USHORT(8) + PathBuffer
        //   注意 MountPointReparseBuffer 没有 Flags 字段
        const size_t reparseDataBytes = 8 + pathBufferBytes;
        // 总 buffer = REPARSE_DATA_BUFFER 头 8 字节 + ReparseDataLength
        const size_t totalBytes = 8 + reparseDataBytes;

        // 用 new[]() 零初始化，省得手动填每个字段
        char* buffer = new char[totalBytes]();
        auto* rdb = reinterpret_cast<REPARSE_DATA_BUFFER*>(buffer);

        rdb->ReparseTag        = IO_REPARSE_TAG_MOUNT_POINT;
        rdb->ReparseDataLength = static_cast<USHORT>(reparseDataBytes);
        rdb->Reserved          = 0;

        rdb->MountPointReparseBuffer.SubstituteNameOffset = 0;
        rdb->MountPointReparseBuffer.SubstituteNameLength =
            static_cast<USHORT>(substituteBytes);
        rdb->MountPointReparseBuffer.PrintNameOffset =
            static_cast<USHORT>(substituteBytes + sizeof(wchar_t));
        rdb->MountPointReparseBuffer.PrintNameLength =
            static_cast<USHORT>(printBytes);

        // 拷贝两段字符串到 PathBuffer
        wchar_t* pathBuf = rdb->MountPointReparseBuffer.PathBuffer;
        std::memcpy(pathBuf, substituteName.c_str(), substituteBytes);
        pathBuf += substituteName.size() + 1;  // 跳过 SubstituteName 的 L'\0'
        std::memcpy(pathBuf, printName.c_str(), printBytes);
        // 末尾的 L'\0' 由 new char[totalBytes]() 的零初始化保证

        // ---- 6. 一次 IO 把 reparse point 钉上去 ----
        DWORD bytesReturned = 0;
        BOOL ok = DeviceIoControl(
            h,
            FSCTL_SET_REPARSE_POINT,
            rdb, static_cast<DWORD>(totalBytes),
            nullptr, 0,
            &bytesReturned,
            nullptr);

        DWORD errCode = ok ? 0 : GetLastError();

        delete[] buffer;
        CloseHandle(h);

        // ---- 7. 失败时清理占位目录 ----
        if (!ok) {
            RemoveDirectoryW(utf8ToWide(target).c_str());
            Logger::instance().error(kLogModule,
                "创建 Junction 失败: DeviceIoControl 拒绝: " + target
                + " -> " + source
                + " (代码 " + std::to_string(errCode) + ")");
            return false;
        }

        Logger::instance().debug(kLogModule,
            "创建 Junction 成功: " + target + " -> " + source);
        return true;
    }

    bool Junction::isJunction(const std::string& path) {
        DWORD attrs = GetFileAttributesW(utf8ToWide(path).c_str());
        if (attrs == INVALID_FILE_ATTRIBUTES) {
            return false;
        }
        // reparse point 包含 Junction / symlink / 云占位符等
        return (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
    }

    bool Junction::isJunctionPointingTo(const std::string& junction,
                                        const std::string& target) {
        // 1. 打开 Junction 本身，不跟随跳转
        //    FILE_FLAG_OPEN_REPARSE_POINT：打开链接本身
        //    FILE_FLAG_BACKUP_SEMANTICS：允许打开目录
        HANDLE h = CreateFileW(
            utf8ToWide(junction).c_str(),
            GENERIC_READ,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            nullptr,
            OPEN_EXISTING,
            FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS,
            nullptr);

        if (h == INVALID_HANDLE_VALUE) {
            return false;
        }

        // 2. 读取 reparse point 数据
        char buf[MAXIMUM_REPARSE_DATA_BUFFER_SIZE] = {};
        DWORD bytesReturned = 0;

        BOOL ok = DeviceIoControl(
            h,
            FSCTL_GET_REPARSE_POINT,
            nullptr, 0,
            buf, sizeof(buf),
            &bytesReturned,
            nullptr);
        CloseHandle(h);

        if (!ok) {
            return false;
        }

        // 3. 检查 tag 是否为挂载点（Junction）
        auto* rdb = reinterpret_cast<REPARSE_DATA_BUFFER*>(buf);
        if (rdb->ReparseTag != IO_REPARSE_TAG_MOUNT_POINT) {
            return false;
        }

        // 4. 从 MountPointReparseBuffer 里取出目标路径
        USHORT offset = rdb->MountPointReparseBuffer.SubstituteNameOffset;
        USHORT length = rdb->MountPointReparseBuffer.SubstituteNameLength;
        const wchar_t* pathBuf = rdb->MountPointReparseBuffer.PathBuffer;

        std::wstring wTarget(
            pathBuf + offset / sizeof(wchar_t),
            length / sizeof(wchar_t));

        // 5. 剥掉 \??\ 前缀
        const std::wstring prefix(kDevicePrefix);
        if (wTarget.rfind(prefix, 0) == 0) {
            wTarget = wTarget.substr(prefix.size());
        }

        // 6. 转成 UTF-8，与 target 做不区分大小写的比较
        std::string narrow = wideToUtf8(wTarget);
        if (narrow.empty()) {
            return false;
        }

        // M09-022 修复：直接 _stricmp 会被尾反斜杠、8.3 短名等等价
        // 路径写法误判成"指向错误"而重建 Junction，带来无谓迁移。
        // 双方先各取一次规范绝对形态再比较
        return _wcsicmp(normalizeForCompare(narrow).c_str(),
                        normalizeForCompare(target).c_str()) == 0;
    }

}