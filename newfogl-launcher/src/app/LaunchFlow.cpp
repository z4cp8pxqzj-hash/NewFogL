#include "app/LaunchFlow.h"

#include <random>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/Config.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "process/ProcessLauncher.h"
#include "ipc/StateParser.h"
#include "ipc/LogForwarder.h"
#include "ipc/RulesParser.h"
#include "guardian/CrashDetector.h"
#include "guardian/CrashAnalyzer.h"

/**
 * LaunchFlow.cpp - 实例启动核心流程实现
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 串联各层模块，完成游戏拉起
 *   · 解析加载器状态并实时回调
 *   · 决定本次启动使用正版账号还是离线身份
 *
 * 依赖：
 *   · 所有底层业务模块
 *   · Config - 账号与离线身份
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        /**
         * 生成一个 v4 UUID
         *
         * 用于未登录时的离线身份；只在配置里没有 UUID 时调用一次
         *
         * @return 形如 3f2a...-...-4xxx-... 的 UUID 字符串
         */
        std::string generateUuidV4() {
            std::random_device rd;
            std::mt19937_64 gen((static_cast<unsigned long long>(rd()) << 32) ^ rd());
            std::uniform_int_distribution<int> dist(0, 255);

            unsigned char bytes[16];
            for (int i = 0; i < 16; ++i) {
                bytes[i] = static_cast<unsigned char>(dist(gen));
            }

            // 版本号 4、变体位 10
            bytes[6] = static_cast<unsigned char>((bytes[6] & 0x0F) | 0x40);
            bytes[8] = static_cast<unsigned char>((bytes[8] & 0x3F) | 0x80);

            const char* hex = "0123456789abcdef";
            std::string out;
            out.reserve(36);
            for (int i = 0; i < 16; ++i) {
                if (i == 4 || i == 6 || i == 8 || i == 10) out += '-';
                out += hex[(bytes[i] >> 4) & 0x0F];
                out += hex[bytes[i] & 0x0F];
            }
            return out;
        }

    }

    int LaunchFlow::run(const std::string& instanceName,
                        std::function<void(const std::string&)> onOutput) {

        // 统一的内部状态上报函数，同时写日志和回调给 UI
        auto report = [&](const std::string& msg) {
            Logger::instance().info(kLogModule, msg);
            if (onOutput) onOutput("[Launcher] " + msg);
        };

        report("========== 开始启动实例: " + instanceName + " ==========");

        // 1. 检查实例是否存在
        if (!InstanceManager::exists(instanceName)) {
            report("[错误] 实例不存在: " + instanceName);
            return 1;
        }

        InstanceConfig cfg = InstanceManager::load(instanceName);

        // 2. 解析玩家身份：已登录用账号，未登录走离线身份
        GlobalConfig global = Config::loadGlobal(PathResolver::getConfigPath());

        std::string playerName;
        std::string playerUuid;

        const Account* account = nullptr;
        for (const auto& acc : global.accounts) {
            if (acc.type != "microsoft" || acc.username.empty()) continue;
            if (!account || acc.isDefault) account = &acc;
        }

        if (account) {
            playerName = account->username;
            playerUuid = account->uuid;
            report("使用正版账号: " + playerName);
        } else {
            // 离线身份：默认名 newfogl，UUID 首次生成后固定写回
            if (global.offline.username.empty()) {
                global.offline.username = "newfogl";
            }
            if (global.offline.uuid.empty()) {
                global.offline.uuid = generateUuidV4();
                Config::saveGlobal(PathResolver::getConfigPath(), global);
                report("首次生成离线玩家 UUID: " + global.offline.uuid);
            }
            playerName = global.offline.username;
            playerUuid = global.offline.uuid;
            report("未登录，使用离线身份: " + playerName);
        }

        // 3. 同步目录（Junction）
        report("正在同步实例目录...");
        JunctionSync::syncAll(instanceName);

        // 4. 解析路径
        std::string jre21Path = PathResolver::getRuntimeDir() + "\\jre-21\\bin\\java.exe";
        std::string loaderJar = PathResolver::getNewFogLDir() + "\\core\\newfog-loader.jar";
        std::string modsDir   = PathResolver::getInstanceModsDir(instanceName);
        std::string cacheDir  = PathResolver::getInstanceCacheDir(instanceName);
        std::string versionsDir = PathResolver::getInstanceDir(instanceName);
        std::string configPath  = PathResolver::getInstanceConfigPath(instanceName);
        std::string logFilePath = PathResolver::getInstanceLogDir(instanceName) + "\\runtime.log";

        // 5. 准备 IPC 工具
        // 文档依据：04 号文档 10.3 节
        LogForwarder logFwd;
        logFwd.setUiCallback([&](const std::string& line) {
            if (onOutput) onOutput("[Log] " + line);
        });

        // 6. 拉起加载器
        report("正在拉起加载器: " + loaderJar);

        ProcessResult result = ProcessLauncher::launchLoader(
            jre21Path, loaderJar, instanceName,
            modsDir, cacheDir, versionsDir, configPath, logFilePath,
            [&](const std::string& line) {
                // 6.1 解析 [STATE] 行
                // 文档依据：04 号文档 10.2 节
                std::string param;
                LoaderState state = StateParser::parseState(line, param);
                if (state != LoaderState::UNKNOWN) {
                    std::string stateMsg = "[STATE] " + StateParser::toString(state);
                    if (!param.empty()) stateMsg += " -> " + param;
                    if (onOutput) onOutput(stateMsg);

                    // 6.2 遇到 PLAN_READY 时，读取 rules
                    // 文档依据：02 号接口文档 5.1 ~ 5.4 节
                    if (state == LoaderState::PLAN_READY) {
                        std::string rulesPath = cacheDir + "\\newfog-rules.json";
                        LoadRules rules;
                        if (RulesParser::load(rulesPath, rules)) {
                            report("启动计划读取成功: " + rules.scriptPath);
                        }
                    }
                } else {
                    // 6.3 普通日志转发
                    logFwd.forward(line);
                }
            },
            playerName, playerUuid, true /* 禁用多人游戏 */);

        // 7. 处理加载器退出结果
        // 文档依据：04 号文档 8.1 / 8.2 节
        report("========== 加载器进程退出，退出码: " + std::to_string(result.exitCode) + " ==========");

        CrashType crash = CrashDetector::detect(result.exitCode);
        if (crash != CrashType::NONE) {
            std::string reason = CrashAnalyzer::analyze(logFilePath);
            report("[错误] 启动失败: " + CrashDetector::toString(crash));
            report("[错误] 分析结论: " + reason);
            return static_cast<int>(result.exitCode);
        }

        report("游戏正常退出");
        return 0;
    }

}