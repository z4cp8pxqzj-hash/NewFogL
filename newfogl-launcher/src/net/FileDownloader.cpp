#include "net/FileDownloader.h"

#include <filesystem>
#include <fstream>
#include <vector>

#include <windows.h>
#include <winhttp.h>

#include "core/Logger.h"
#include "core/Sha1.h"
#include "net/WinHttpProxy.h"

/**
 * FileDownloader.cpp - WinHTTP 流式下载实现
 *
 * 说明：
 *   · 先写 .part，校验通过后才改名为正式文件
 *   · 已存在且 SHA-1 匹配的文件直接跳过
 *   · 接收超时 30 秒，适合大文件
 *   · M09-002：接收结束必须与 Content-Length 相符（可得时），
 *     空响应一律按失败处理；SHA-1 缺失的任务记录告警
 *   · M09-003：.part → 正式文件用 MoveFileExW 原子替换，
 *     不再"先删目标再改名"留下断电窗口
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr int kChunkSize = 64 * 1024;
        constexpr const char* kLogModule = "Launcher";

        std::wstring toWide(const std::string& s) {
            if (s.empty()) return std::wstring();
            int len = MultiByteToWideChar(CP_UTF8, 0, s.data(),
                                          static_cast<int>(s.size()), nullptr, 0);
            std::wstring w(static_cast<size_t>(len), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, s.data(),
                                static_cast<int>(s.size()), &w[0], len);
            return w;
        }

        struct Handle {
            HINTERNET h = nullptr;
            ~Handle() { if (h) WinHttpCloseHandle(h); }
        };

        /**
         * 判断文件是否已存在且校验通过
         *
         * M09-002：无哈希任务不再无条件放行——先做非空长度检查，
         * 并记录告警，让"损坏包被当成已完好"至少可见
         *
         * @param task 下载任务
         * @return 可跳过返回 true
         */
        bool alreadyValid(const DownloadTask& task) {
            std::error_code ec;
            if (!std::filesystem::exists(std::filesystem::path(toWide(task.savePath)), ec)) return false;
            if (task.sha1.empty()) {
                const auto size = std::filesystem::file_size(
                    std::filesystem::path(toWide(task.savePath)), ec);
                if (ec || size == 0) return false;
                Logger::instance().warn(kLogModule,
                    "下载任务未提供 SHA-1，跳过校验按现有文件复用: "
                    + task.savePath);
                return true;
            }
            return Sha1::ofFile(task.savePath) == task.sha1;
        }

    }

    bool FileDownloader::verifySha1(const DownloadTask& task) {
        if (task.sha1.empty()) {
            Logger::instance().warn(kLogModule,
                "下载任务未提供 SHA-1，无法校验: " + task.savePath);
            return true;
        }
        return Sha1::ofFile(task.savePath) == task.sha1;
    }

    bool FileDownloader::download(const DownloadTask& task,
                                  const Progress& progress,
                                  std::string& error) {
        if (alreadyValid(task)) {
            if (progress) {
                progress(DownloadProgress{ task.size, task.size });
            }
            return true;
        }

        const std::wstring wurl = toWide(task.url);

        URL_COMPONENTS uc{};
        uc.dwStructSize      = sizeof(uc);
        uc.dwSchemeLength    = static_cast<DWORD>(-1);
        uc.dwHostNameLength  = static_cast<DWORD>(-1);
        uc.dwUrlPathLength   = static_cast<DWORD>(-1);
        uc.dwExtraInfoLength = static_cast<DWORD>(-1);

        if (!WinHttpCrackUrl(wurl.c_str(), static_cast<DWORD>(wurl.size()), 0, &uc)) {
            error = "URL 解析失败: " + task.url;
            return false;
        }

        std::wstring host(uc.lpszHostName, uc.dwHostNameLength);
        std::wstring path(uc.lpszUrlPath, uc.dwUrlPathLength);
        if (uc.dwExtraInfoLength > 0) {
            path.append(uc.lpszExtraInfo, uc.dwExtraInfoLength);
        }

        Handle session;
        session.h = WinHttpOpen(L"NewFogL/1.0",
                                WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
                                WINHTTP_NO_PROXY_NAME,
                                WINHTTP_NO_PROXY_BYPASS, 0);
        if (!session.h) {
            error = "WinHttpOpen 失败";
            return false;
        }
        // DEFAULT_PROXY 不会自动使用「Internet 选项」里的用户代理，
        // 这里显式套用系统代理，否则资源站下载会直连超时
        WinHttpProxy::applyFromSystem(session.h, wurl);
        WinHttpSetTimeouts(session.h, 10000, 10000, 30000, 60000);
        // M09-009：TLS 下限显式约束（位集语义：可接受协议全部列入）
        {
            DWORD protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2;
#ifdef WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3
            protocols |= WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3;
#endif
            WinHttpSetOption(session.h, WINHTTP_OPTION_SECURE_PROTOCOLS,
                             &protocols, sizeof(protocols));
        }

        Handle conn;
        conn.h = WinHttpConnect(session.h, host.c_str(), uc.nPort, 0);
        if (!conn.h) {
            error = "WinHttpConnect 失败";
            return false;
        }

        const DWORD flags = (uc.nScheme == INTERNET_SCHEME_HTTPS)
                                ? WINHTTP_FLAG_SECURE : 0;

        Handle request;
        request.h = WinHttpOpenRequest(conn.h, L"GET", path.c_str(),
                                       nullptr, WINHTTP_NO_REFERER,
                                       WINHTTP_DEFAULT_ACCEPT_TYPES, flags);
        if (!request.h) {
            error = "WinHttpOpenRequest 失败";
            return false;
        }

        // 禁止 HTTPS 重定向降级到 HTTP，避免下载内容被中间人替换
        DWORD redirectPolicy = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
        WinHttpSetOption(request.h, WINHTTP_OPTION_REDIRECT_POLICY,
                         &redirectPolicy, sizeof(redirectPolicy));

        if (!WinHttpSendRequest(request.h, WINHTTP_NO_ADDITIONAL_HEADERS, 0,
                                WINHTTP_NO_REQUEST_DATA, 0, 0, 0)) {
            error = "WinHttpSendRequest 失败: " + task.url;
            return false;
        }

        if (!WinHttpReceiveResponse(request.h, nullptr)) {
            error = "WinHttpReceiveResponse 失败: " + task.url;
            return false;
        }

        DWORD status = 0;
        DWORD length = sizeof(status);
        WinHttpQueryHeaders(request.h,
                            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                            WINHTTP_HEADER_NAME_BY_INDEX, &status, &length,
                            WINHTTP_NO_HEADER_INDEX);
        if (status != 200) {
            error = "HTTP " + std::to_string(status) + ": " + task.url;
            return false;
        }

        // 确保父目录存在
        std::error_code ec;
        std::filesystem::create_directories(
            std::filesystem::path(toWide(task.savePath)).parent_path(), ec);

        const std::string partPath = task.savePath + ".part";
        std::ofstream out(std::filesystem::path(toWide(partPath)),
                          std::ios::binary | std::ios::trunc);
        if (!out.is_open()) {
            error = "无法写入临时文件: " + partPath;
            return false;
        }

        long long total = task.size;
        DWORD headerLength = sizeof(long long);
        long long headerValue = 0;
        bool hasContentLength = false;
        if (WinHttpQueryHeaders(request.h,
                                WINHTTP_QUERY_CONTENT_LENGTH | WINHTTP_QUERY_FLAG_NUMBER64,
                                WINHTTP_HEADER_NAME_BY_INDEX, &headerValue,
                                &headerLength, WINHTTP_NO_HEADER_INDEX)) {
            total = headerValue;
            hasContentLength = true;
        }

        long long done = 0;
        std::vector<char> buffer(kChunkSize);

        // 实际接收量上限：防止服务端无视 Content-Length 无限推流写满磁盘
        const long long maxBytes = task.size > 0
            ? task.size + 1024LL * 1024
            : 2LL * 1024 * 1024 * 1024;

        while (true) {
            DWORD available = 0;
            if (!WinHttpQueryDataAvailable(request.h, &available)) {
                out.close();
                std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
                error = "读取数据失败: " + task.url;
                return false;
            }
            if (available == 0) break;

            const DWORD want = available < kChunkSize ? available : kChunkSize;
            DWORD read = 0;
            if (!WinHttpReadData(request.h, buffer.data(), want, &read)) {
                out.close();
                std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
                error = "接收数据失败: " + task.url;
                return false;
            }
            if (read == 0) break;

            out.write(buffer.data(), static_cast<std::streamsize>(read));
            done += read;

            if (done > maxBytes) {
                out.close();
                std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
                error = "接收数据超过预期大小: " + task.url;
                return false;
            }

            if (progress) {
                progress(DownloadProgress{ done, total });
            }
        }

        out.close();
        if (!out.good()) {
            std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
            error = "写入文件失败: " + task.savePath;
            return false;
        }

        // M09-002 修复：接收完整性必须闭环——空响应、以及与
        // Content-Length 不符的截断包都按失败处理；此前只有
        // 上限保护，缺下限校验，截断的 .part 能带着"下载成功"落地
        if (done == 0) {
            std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
            error = "响应体为空: " + task.url;
            return false;
        }
        if (hasContentLength && done != total) {
            std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
            error = "接收不完整（实际 " + std::to_string(done)
                    + " 字节，应答头声明 " + std::to_string(total) + "）: "
                    + task.url;
            return false;
        }

        // 校验通过后才改名为正式文件
        if (!task.sha1.empty()) {
            const std::string actual = Sha1::ofFile(partPath);
            if (actual != task.sha1) {
                std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
                error = "SHA-1 校验失败: " + task.savePath;
                return false;
            }
        } else {
            Logger::instance().warn(kLogModule,
                "下载任务未提供 SHA-1，仅完成长度校验: " + task.savePath);
        }

        // M09-003 修复：同卷原子替换（NTFS 上 MOVEFILE_REPLACE_EXISTING
        // 是原子操作），不再"先删目标再改名"——旧文件在替换完成前
        // 始终完整存在，断电/崩溃不会两头皆失
        if (!MoveFileExW(toWide(partPath).c_str(),
                         toWide(task.savePath).c_str(),
                         MOVEFILE_REPLACE_EXISTING)) {
            std::filesystem::remove(std::filesystem::path(toWide(partPath)), ec);
            error = "原子替换失败（GetLastError=" + std::to_string(GetLastError())
                    + "）: " + task.savePath;
            return false;
        }

        return true;
    }

}