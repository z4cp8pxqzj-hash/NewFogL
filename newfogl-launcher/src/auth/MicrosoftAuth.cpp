#include "auth/MicrosoftAuth.h"

#include <chrono>
#include <filesystem>
#include <thread>

#include <windows.h>

#include <nlohmann/json.hpp>

#include "auth/TokenCrypto.h"
#include "core/Config.h"
#include "core/PathResolver.h"
#include "net/HttpClient.h"

/**
 * MicrosoftAuth.cpp - 设备码登录实现
 *
 * 说明：
 *   · 应用类型为“个人 Microsoft 帐户”，端点固定用 consumers
 *   · Xbox Live / XSTS 的错误码会翻译成可读提示
 *   · 登录成功后 Minecraft 令牌与微软刷新令牌都经 DPAPI 加密
 *   · 玩家档案里的皮肤地址一并保存，供 Sidebar 生成头像
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr const char* kXboxAuthUrl  = "https://user.auth.xboxlive.com/user/authenticate";
        constexpr const char* kXstsUrl      = "https://xsts.auth.xboxlive.com/xsts/authorize";
        constexpr const char* kMcLoginUrl   = "https://api.minecraftservices.com/authentication/login_with_xbox";
        constexpr const char* kProfileUrl   = "https://api.minecraftservices.com/minecraft/profile";

        /**
         * UTF-8 路径转宽字符
         *
         * @param path UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         *
         * 注意事项：
         *   · 配置文件位于 exe 同级 NewFogL 目录，可能包含中文；
         *     必须先转宽字符，否则父目录创建会失败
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
         * UTF-8 路径转 std::filesystem::path
         *
         * @param path UTF-8 编码的路径
         * @return 可安全操作中文路径的对象
         */
        std::filesystem::path toPath(const std::string& path) {
            return std::filesystem::path(utf8ToWide(path));
        }

        /**
         * 睡眠并支持取消
         *
         * @param seconds   总秒数
         * @param cancelled 取消回调
         * @return 被取消返回 true
         */
        bool sleepWithCancel(int seconds, const std::function<bool()>& cancelled) {
            for (int i = 0; i < seconds; ++i) {
                if (cancelled && cancelled()) return true;
                std::this_thread::sleep_for(std::chrono::seconds(1));
            }
            return cancelled && cancelled();
        }

    }

    bool MicrosoftAuth::startDeviceCode(DeviceCodeInfo& out, std::string& error) {
        const std::string body =
            std::string("client_id=") + kClientId +
            "&scope=XboxLive.signin%20offline_access";

        HttpResponse resp = HttpClient::postForm(kDeviceCodeUrl, body);
        if (!resp.ok()) {
            error = "申请设备码失败（HTTP " + std::to_string(resp.statusCode) + "）。" + resp.error;
            return false;
        }

        try {
            const nlohmann::json j = nlohmann::json::parse(resp.body);
            out.deviceCode      = j.value("device_code", "");
            out.userCode        = j.value("user_code", "");
            out.verificationUri = j.value("verification_uri", "");
            out.expiresIn       = j.value("expires_in", 900);
            out.interval        = j.value("interval", 5);
            out.message         = j.value("message", "");
        } catch (const std::exception&) {
            error = "设备码响应无法解析。";
            return false;
        }

        if (out.deviceCode.empty() || out.userCode.empty()) {
            error = "设备码响应缺少必要字段。";
            return false;
        }

        return true;
    }

    LoginResult MicrosoftAuth::pollAndLogin(const DeviceCodeInfo& info,
                                            std::function<bool()> cancelled) {
        LoginResult result;

        // 1. 轮询令牌端点
        std::string msaToken;
        std::string refreshToken;
        int interval = info.interval > 0 ? info.interval : 5;
        const int maxTries = info.expiresIn / (interval > 0 ? interval : 5);

        for (int tries = 0; tries < maxTries; ++tries) {
            if (cancelled && cancelled()) {
                result.message = "已取消登录。";
                return result;
            }

            const std::string body =
                std::string("grant_type=urn:ietf:params:oauth:grant-type:device_code")
                + "&client_id=" + kClientId
                + "&device_code=" + info.deviceCode;

            HttpResponse resp = HttpClient::postForm(kTokenUrl, body);

            if (resp.ok()) {
                try {
                    const nlohmann::json j = nlohmann::json::parse(resp.body);
                    msaToken     = j.value("access_token", "");
                    refreshToken = j.value("refresh_token", "");
                } catch (const std::exception&) {
                    result.message = "令牌响应无法解析。";
                    return result;
                }
                if (!msaToken.empty()) break;
            } else {
                std::string err;
                try {
                    const nlohmann::json j = nlohmann::json::parse(resp.body);
                    err = j.value("error", "");
                } catch (...) {}

                if (err == "authorization_pending") {
                    // 用户还没完成授权，继续等
                } else if (err == "slow_down") {
                    interval += 5;
                } else if (err == "expired_token" || err == "code_expired") {
                    result.message = "设备码已过期，请重新登录。";
                    return result;
                } else if (!err.empty()) {
                    result.message = "授权失败: " + err;
                    return result;
                } else {
                    result.message = "令牌请求失败（HTTP "
                                   + std::to_string(resp.statusCode) + "）。";
                    return result;
                }
            }

            if (sleepWithCancel(interval, cancelled)) {
                result.message = "已取消登录。";
                return result;
            }
        }

        if (msaToken.empty()) {
            result.message = "等待授权超时，请重新登录。";
            return result;
        }

        // 2. Xbox Live 认证
        nlohmann::json xblReq = {
            {"Properties", {
                {"AuthMethod", "RPS"},
                {"SiteName",   "user.auth.xboxlive.com"},
                {"RpsTicket",  "d=" + msaToken}
            }},
            {"RelyingParty", "http://auth.xboxlive.com"},
            {"TokenType",    "JWT"}
        };

        HttpResponse xblResp = HttpClient::postJson(kXboxAuthUrl, xblReq.dump());
        if (!xblResp.ok()) {
            result.message = "Xbox Live 认证失败（HTTP "
                           + std::to_string(xblResp.statusCode) + "）。";
            return result;
        }

        std::string xblToken;
        std::string uhs;
        try {
            const nlohmann::json j = nlohmann::json::parse(xblResp.body);
            xblToken = j.value("Token", "");
            uhs = j["DisplayClaims"]["xui"][0].value("uhs", "");
        } catch (const std::exception&) {
            result.message = "Xbox Live 响应无法解析。";
            return result;
        }

        // 3. XSTS 授权
        nlohmann::json xstsReq = {
            {"Properties", {
                {"SandboxId",  "RETAIL"},
                {"UserTokens", nlohmann::json::array({ xblToken })}
            }},
            {"RelyingParty", "rp://api.minecraftservices.com/"},
            {"TokenType",    "JWT"}
        };

        HttpResponse xstsResp = HttpClient::postJson(kXstsUrl, xstsReq.dump());
        if (xstsResp.statusCode == 401) {
            int xerr = 0;
            try {
                const nlohmann::json j = nlohmann::json::parse(xstsResp.body);
                xerr = j.value("XErr", 0);
            } catch (...) {}

            if (xerr == 2148916233) {
                result.message = "该账号没有 Minecraft: Java 版。";
            } else if (xerr == 2148916238) {
                result.message = "该账号所在国家/地区不支持 Xbox Live。";
            } else {
                result.message = "XSTS 授权被拒绝（XErr " + std::to_string(xerr) + "）。";
            }
            return result;
        }
        if (!xstsResp.ok()) {
            result.message = "XSTS 授权失败（HTTP "
                           + std::to_string(xstsResp.statusCode) + "）。";
            return result;
        }

        std::string xstsToken;
        try {
            const nlohmann::json j = nlohmann::json::parse(xstsResp.body);
            xstsToken = j.value("Token", "");
            uhs = j["DisplayClaims"]["xui"][0].value("uhs", uhs);
        } catch (const std::exception&) {
            result.message = "XSTS 响应无法解析。";
            return result;
        }

        // 4. Minecraft 登录
        nlohmann::json mcReq = {
            {"identityToken", "XBL3.0 x=" + uhs + ";" + xstsToken}
        };

        HttpResponse mcResp = HttpClient::postJson(kMcLoginUrl, mcReq.dump());
        if (!mcResp.ok()) {
            if (mcResp.statusCode == 401
                || mcResp.body.find("Invalid app registration") != std::string::npos) {
                result.message = "应用尚未通过 Mojang 审核（Invalid app registration），请先提交审核。";
            } else {
                result.message = "Minecraft 登录失败（HTTP "
                               + std::to_string(mcResp.statusCode) + "）。";
            }
            return result;
        }

        std::string mcToken;
        try {
            const nlohmann::json j = nlohmann::json::parse(mcResp.body);
            mcToken = j.value("access_token", "");
        } catch (const std::exception&) {
            result.message = "Minecraft 登录响应无法解析。";
            return result;
        }

        // 5. 玩家档案
        HttpResponse profile = HttpClient::get(kProfileUrl, mcToken);
        if (!profile.ok()) {
            result.message = "获取玩家档案失败（HTTP "
                           + std::to_string(profile.statusCode) + "）。";
            return result;
        }

        try {
            const nlohmann::json j = nlohmann::json::parse(profile.body);
            result.username = j.value("name", "");
            result.uuid     = j.value("id", "");

            // 档案里的 skins 数组按顺序给出账号皮肤纹理，取第一个即可
            // 统一改用 https，避免明文下载纹理
            if (j.contains("skins") && j["skins"].is_array() && !j["skins"].empty()) {
                result.skinUrl = j["skins"][0].value("url", "");
                if (result.skinUrl.rfind("http://", 0) == 0) {
                    result.skinUrl.replace(0, 7, "https://");
                }
            }
        } catch (const std::exception&) {
            result.message = "玩家档案无法解析。";
            return result;
        }

        if (result.username.empty()) {
            result.message = "玩家档案缺少用户名。";
            return result;
        }

        result.accessToken  = mcToken;
        result.refreshToken = refreshToken;
        result.ok = true;
        result.message = "登录成功。";
        return result;
    }

    bool MicrosoftAuth::saveAccount(const LoginResult& result, std::string& error) {
        if (!result.ok) {
            error = "登录结果无效，未保存。";
            return false;
        }

        const std::string configPath = PathResolver::getConfigPath();
        const std::filesystem::path p = toPath(configPath);
        std::error_code ec;
        std::filesystem::create_directories(p.parent_path(), ec);

        // 读改写放进同一把锁，避免与设置页保存互相覆盖
        Config::updateGlobal(configPath, [&result](GlobalConfig& cfg) {
            bool replaced = false;
            for (auto& acc : cfg.accounts) {
                if (acc.type != "microsoft") continue;
                if (acc.uuid == result.uuid || acc.username == result.username) {
                    acc.username     = result.username;
                    acc.uuid         = result.uuid;
                    acc.skinUrl      = result.skinUrl;
                    acc.accessToken  = TokenCrypto::protect(result.accessToken);
                    acc.refreshToken = TokenCrypto::protect(result.refreshToken);
                    acc.isDefault    = true;
                    replaced = true;
                } else {
                    acc.isDefault = false;
                }
            }

            if (!replaced) {
                for (auto& acc : cfg.accounts) acc.isDefault = false;

                Account acc;
                acc.id           = result.uuid;
                acc.type         = "microsoft";
                acc.username     = result.username;
                acc.uuid         = result.uuid;
                acc.skinUrl      = result.skinUrl;
                acc.accessToken  = TokenCrypto::protect(result.accessToken);
                acc.refreshToken = TokenCrypto::protect(result.refreshToken);
                acc.isDefault    = true;
                cfg.accounts.push_back(acc);
            }
        });
        error.clear();
        return true;
    }

}