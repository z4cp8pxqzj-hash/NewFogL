#include "net/HttpClient.h"

#include <windows.h>
#include <winhttp.h>

#include <string>

#include "core/Logger.h"
#include "net/WinHttpProxy.h"

/**
 * HttpClient.cpp - WinHTTP 同步请求实现
 *
 * 说明：
 *   · URL 由 WinHttpCrackUrl 拆分，自动识别 https 并启用安全标志
 *   · 超时：连接 5 秒、发送 5 秒、接收 10 秒
 *   · 只实现同步请求，异步由调用方放在工作线程里
 *   · M09-009：会话级显式约束 TLS 1.2+（不再依赖系统默认），
 *     请求级开启证书吊销校验；明文 http 请求记录告警
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Net";

        std::wstring toWide(const std::string& s) {
            if (s.empty()) return std::wstring();
            int len = MultiByteToWideChar(CP_UTF8, 0, s.data(),
                                          static_cast<int>(s.size()), nullptr, 0);
            std::wstring w(static_cast<size_t>(len), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, s.data(),
                                static_cast<int>(s.size()), &w[0], len);
            return w;
        }

        /**
         * 句柄守卫，析构时自动关闭
         */
        struct Handle {
            HINTERNET h = nullptr;
            ~Handle() { if (h) WinHttpCloseHandle(h); }
        };

        /**
         * 会话级 TLS 协议白名单（M09-009）
         *
         * WINHTTP_OPTION_SECURE_PROTOCOLS 是精确位集而非"最低版本"，
         * 因此必须把可接受协议全部列入，只写 TLS1_2 会把 TLS1_3 也禁掉
         */
        void applySecureProtocols(HINTERNET session) {
            DWORD protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2;
#ifdef WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3
            protocols |= WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3;
#endif
            WinHttpSetOption(session, WINHTTP_OPTION_SECURE_PROTOCOLS,
                             &protocols, sizeof(protocols));
        }

    }

    HttpResponse HttpClient::get(const std::string& url,
                                 const std::string& bearerToken) {
        return request("GET", url, "", "", bearerToken);
    }

    HttpResponse HttpClient::postForm(const std::string& url,
                                      const std::string& body,
                                      const std::string& bearerToken) {
        return request("POST", url,
                       "application/x-www-form-urlencoded", body, bearerToken);
    }

    HttpResponse HttpClient::postJson(const std::string& url,
                                      const std::string& jsonBody,
                                      const std::string& bearerToken) {
        return request("POST", url, "application/json", jsonBody, bearerToken);
    }

    HttpResponse HttpClient::request(const std::string& method,
                                     const std::string& url,
                                     const std::string& contentType,
                                     const std::string& body,
                                     const std::string& bearerToken) {
        HttpResponse resp;

        const std::wstring wurl = toWide(url);

        URL_COMPONENTS uc{};
        uc.dwStructSize      = sizeof(uc);
        uc.dwSchemeLength    = static_cast<DWORD>(-1);
        uc.dwHostNameLength  = static_cast<DWORD>(-1);
        uc.dwUrlPathLength   = static_cast<DWORD>(-1);
        uc.dwExtraInfoLength = static_cast<DWORD>(-1);

        if (!WinHttpCrackUrl(wurl.c_str(), static_cast<DWORD>(wurl.size()), 0, &uc)) {
            resp.error = "URL 解析失败";
            return resp;
        }

        // M09-009：明文 http 不拒绝（官方源存在 http 镜像），但必须可见
        if (uc.nScheme == INTERNET_SCHEME_HTTP) {
            Logger::instance().warn(kLogModule,
                "明文 HTTP 请求，链路不受加密保护: " + url);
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
            resp.error = "WinHttpOpen 失败";
            return resp;
        }
        // 登录与 API 请求同样要沿用系统代理
        WinHttpProxy::applyFromSystem(session.h, wurl);
        WinHttpSetTimeouts(session.h, 5000, 5000, 10000, 15000);
        // M09-009：TLS 下限显式约束
        applySecureProtocols(session.h);

        Handle conn;
        conn.h = WinHttpConnect(session.h, host.c_str(), uc.nPort, 0);
        if (!conn.h) {
            resp.error = "WinHttpConnect 失败";
            return resp;
        }

        const DWORD flags = (uc.nScheme == INTERNET_SCHEME_HTTPS)
                                ? WINHTTP_FLAG_SECURE : 0;

        const std::wstring wmethod = toWide(method);

        Handle requestHandle;
        requestHandle.h = WinHttpOpenRequest(conn.h, wmethod.c_str(), path.c_str(),
                                             nullptr, WINHTTP_NO_REFERER,
                                             WINHTTP_DEFAULT_ACCEPT_TYPES, flags);
        if (!requestHandle.h) {
            resp.error = "WinHttpOpenRequest 失败";
            return resp;
        }

        // 禁止 HTTPS 重定向降级到 HTTP，避免响应被中间人替换
        DWORD redirectPolicy = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
        WinHttpSetOption(requestHandle.h, WINHTTP_OPTION_REDIRECT_POLICY,
                         &redirectPolicy, sizeof(redirectPolicy));

        // M09-009：显式开启证书吊销校验（默认交给系统策略，拦截被吊销证书
        // 才不依赖宿主机配置）
        DWORD revocation = WINHTTP_ENABLE_SSL_REVOCATION;
        WinHttpSetOption(requestHandle.h, WINHTTP_OPTION_ENABLE_FEATURE,
                         &revocation, sizeof(revocation));

        WinHttpAddRequestHeaders(requestHandle.h, L"Accept: application/json",
                                 static_cast<DWORD>(-1), WINHTTP_ADDREQ_FLAG_ADD);

        if (!contentType.empty()) {
            const std::wstring header = L"Content-Type: " + toWide(contentType);
            WinHttpAddRequestHeaders(requestHandle.h, header.c_str(),
                                     static_cast<DWORD>(-1), WINHTTP_ADDREQ_FLAG_ADD);
        }

        if (!bearerToken.empty()) {
            const std::wstring header = L"Authorization: Bearer " + toWide(bearerToken);
            WinHttpAddRequestHeaders(requestHandle.h, header.c_str(),
                                     static_cast<DWORD>(-1),
                                     WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);
        }

        LPVOID bodyPtr = body.empty() ? WINHTTP_NO_REQUEST_DATA
                                      : const_cast<char*>(body.data());
        const DWORD bodySize = static_cast<DWORD>(body.size());

        if (!WinHttpSendRequest(requestHandle.h, WINHTTP_NO_ADDITIONAL_HEADERS, 0,
                                bodyPtr, bodySize, bodySize, 0)) {
            resp.error = "WinHttpSendRequest 失败";
            return resp;
        }

        if (!WinHttpReceiveResponse(requestHandle.h, nullptr)) {
            resp.error = "WinHttpReceiveResponse 失败";
            return resp;
        }

        DWORD status = 0;
        DWORD len = sizeof(status);
        WinHttpQueryHeaders(requestHandle.h,
                            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                            WINHTTP_HEADER_NAME_BY_INDEX, &status, &len,
                            WINHTTP_NO_HEADER_INDEX);
        resp.statusCode = static_cast<int>(status);

        // 响应体上限：异常或恶意响应不应耗尽进程内存
        constexpr size_t kMaxBodySize = 16ULL * 1024 * 1024;
        size_t totalRead = 0;

        DWORD available = 0;
        do {
            available = 0;
            if (!WinHttpQueryDataAvailable(requestHandle.h, &available)) {
                resp.error = "WinHttpQueryDataAvailable 失败";
                break;
            }
            if (available == 0) break;

            std::string chunk(available, '\0');
            DWORD read = 0;
            if (!WinHttpReadData(requestHandle.h, &chunk[0], available, &read)) {
                resp.error = "WinHttpReadData 失败";
                break;
            }
            chunk.resize(read);

            totalRead += read;
            if (totalRead > kMaxBodySize) {
                resp.error = "响应体超过大小上限";
                resp.body.clear();
                resp.statusCode = 0;
                break;
            }

            resp.body += chunk;
        } while (available > 0);

        return resp;
    }

}