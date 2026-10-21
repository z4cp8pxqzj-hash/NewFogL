#pragma once

#include <string>

/**
 * HttpClient.h - 基于 WinHTTP 的最小 HTTP 客户端
 *
 * 职责：
 *   · 提供同步 GET / POST（表单、JSON）
 *   · 支持附加 Bearer 令牌
 *
 * 不负责：
 *   · 并发与异步（调用方自行决定在哪个线程执行）
 *   · 文件下载与断点续传（由 resource 层负责）
 *
 * 依赖：
 *   · Windows WinHTTP
 *
 * 被依赖：
 *   · auth/AuthService - 校验令牌与所有权
 *   · auth/MicrosoftAuth - 设备码登录流程
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * HTTP 响应
     */
    struct HttpResponse {
        int         statusCode = 0;   // 0 表示请求根本没发出去
        std::string body;             // 响应体（UTF-8）
        std::string error;            // 失败原因

        /**
         * 是否为 2xx
         *
         * @return 成功返回 true
         */
        bool ok() const { return statusCode >= 200 && statusCode < 300; }
    };

    class HttpClient {
    public:
        /**
         * 同步 GET
         *
         * @param url         完整 URL
         * @param bearerToken 可选 Bearer 令牌
         * @return 响应
         */
        static HttpResponse get(const std::string& url,
                                const std::string& bearerToken = "");

        /**
         * 同步 POST 表单（application/x-www-form-urlencoded）
         *
         * @param url  完整 URL
         * @param body 已编码的表单体
         * @param bearerToken 可选 Bearer 令牌
         * @return 响应
         */
        static HttpResponse postForm(const std::string& url,
                                     const std::string& body,
                                     const std::string& bearerToken = "");

        /**
         * 同步 POST JSON（application/json）
         *
         * @param url     完整 URL
         * @param jsonBody JSON 字符串
         * @param bearerToken 可选 Bearer 令牌
         * @return 响应
         */
        static HttpResponse postJson(const std::string& url,
                                     const std::string& jsonBody,
                                     const std::string& bearerToken = "");

    private:
        /**
         * 统一的请求实现
         *
         * @param method       GET / POST
         * @param url          完整 URL
         * @param contentType  内容类型；空表示不带请求体
         * @param body         请求体
         * @param bearerToken  可选 Bearer 令牌
         * @return 响应
         */
        static HttpResponse request(const std::string& method,
                                    const std::string& url,
                                    const std::string& contentType,
                                    const std::string& body,
                                    const std::string& bearerToken);
    };

}