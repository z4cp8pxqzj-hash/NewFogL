#pragma once

#include <windows.h>
#include <winhttp.h>

#include <string>

/**
 * WinHttpProxy.h - 让 WinHTTP 会话沿用 Windows 用户代理
 *
 * 职责：
 *   · 读取当前用户的 IE / 系统代理（命名代理、PAC、自动发现）
 *   · 把结果设置到 WinHTTP 会话上，避免 downloads 直连被墙
 *
 * 不负责：
 *   · 代理认证对话框
 *   · 代理连通性测试
 *
 * 说明：
 *   · WinHttpOpen 默认的 DEFAULT_PROXY 只认 WinHTTP 自己的代理配置，
 *     不会自动使用「Internet 选项」里的用户代理，所以必须显式设置
 *   · 设置失败时保持原状（直连），不阻断下载以外的流程
 *
 * @author NewFogL
 * @since 1.3.0
 */
namespace NewFogL {

    namespace WinHttpProxy {

        /**
         * 按 URL 给会话套用系统代理
         *
         * @param session WinHTTP 会话句柄
         * @param url     目标 URL（PAC 按 URL 选择代理时需要）
         */
        inline void applyFromSystem(HINTERNET session, const std::wstring& url) {
            if (!session) {
                return;
            }

            WINHTTP_CURRENT_USER_IE_PROXY_CONFIG config{};
            if (!WinHttpGetIEProxyConfigForCurrentUser(&config)) {
                return;
            }

            if (config.lpszProxy && *config.lpszProxy) {
                // 命名代理：最常见的 127.0.0.1:7890 形式
                WINHTTP_PROXY_INFO info{};
                info.dwAccessType = WINHTTP_ACCESS_TYPE_NAMED_PROXY;
                info.lpszProxy = config.lpszProxy;
                info.lpszProxyBypass = config.lpszProxyBypass;
                WinHttpSetOption(session, WINHTTP_OPTION_PROXY,
                                 &info, sizeof(info));
            } else if (config.lpszAutoConfigUrl && *config.lpszAutoConfigUrl) {
                // PAC 脚本
                WINHTTP_AUTOPROXY_OPTIONS options{};
                options.dwFlags = WINHTTP_AUTOPROXY_CONFIG_URL;
                options.lpszAutoConfigUrl = config.lpszAutoConfigUrl;
                options.fAutoLogonIfChallenged = TRUE;

                WINHTTP_PROXY_INFO info{};
                if (WinHttpGetProxyForUrl(session, url.c_str(), &options, &info)) {
                    WinHttpSetOption(session, WINHTTP_OPTION_PROXY,
                                     &info, sizeof(info));
                    if (info.lpszProxy) GlobalFree(info.lpszProxy);
                    if (info.lpszProxyBypass) GlobalFree(info.lpszProxyBypass);
                }
            } else if (config.fAutoDetect) {
                // WPAD / DHCP 自动发现
                WINHTTP_AUTOPROXY_OPTIONS options{};
                options.dwFlags = WINHTTP_AUTOPROXY_AUTO_DETECT;
                options.dwAutoDetectFlags = WINHTTP_AUTO_DETECT_TYPE_DHCP
                                          | WINHTTP_AUTO_DETECT_TYPE_DNS_A;

                WINHTTP_PROXY_INFO info{};
                if (WinHttpGetProxyForUrl(session, url.c_str(), &options, &info)) {
                    WinHttpSetOption(session, WINHTTP_OPTION_PROXY,
                                     &info, sizeof(info));
                    if (info.lpszProxy) GlobalFree(info.lpszProxy);
                    if (info.lpszProxyBypass) GlobalFree(info.lpszProxyBypass);
                }
            }

            if (config.lpszProxy) GlobalFree(config.lpszProxy);
            if (config.lpszProxyBypass) GlobalFree(config.lpszProxyBypass);
            if (config.lpszAutoConfigUrl) GlobalFree(config.lpszAutoConfigUrl);
        }

    }

}
