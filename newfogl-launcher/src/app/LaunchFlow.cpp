#include "app/LaunchFlow.h"

#include <iostream>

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
 *
 * 依赖：
 *   · 所有底层模块
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {
        constexpr const char* kLogModule = "Launcher";
    }

    int LaunchFlow::run(const std::string& instanceName) {
        std::cout << "========== 开始启动实例: " << instanceName << " ==========" << std::endl;

        // 1. 检查实例是否存在
        if (!InstanceManager::exists(instanceName)) {
            Logger::instance().error(kLogModule, "实例不存在: " + instanceName);
            return 1;
        }

        InstanceConfig cfg = InstanceManager::load(instanceName);

        // 2. 同步目录（Junction）
        Logger::instance().info(kLogModule, "正在同步实例目录...");
        JunctionSync::syncAll(instanceName);

        // 3. 解析路径
        // 此处为真实环境的路径推导，目前测试环境中可能是空的
        std::string jre21Path = PathResolver::getRuntimeDir() + "\\jre-21\\bin\\java.exe";
        std::string loaderJar = PathResolver::getNewFogLDir() + "\\core\\newfog-loader.jar";
        std::string modsDir   = PathResolver::getInstanceModsDir(instanceName);
        std::string cacheDir  = PathResolver::getInstanceCacheDir(instanceName);
        std::string versionsDir = PathResolver::getInstanceDir(instanceName);
        std::string configPath  = PathResolver::getInstanceConfigPath(instanceName);
        std::string logFilePath = PathResolver::getInstanceLogDir(instanceName) + "\\runtime.log";

        // 4. 准备 IPC 工具
        LogForwarder logFwd;
        // 暂时把日志打印到控制台
        logFwd.setUiCallback([](const std::string& line) {
            std::cout << "[Game/Log] " << line << std::endl;
        });

        // 5. 拉起加载器
        Logger::instance().info(kLogModule, "正在拉起加载器: " + loaderJar);
        
        ProcessResult result = ProcessLauncher::launchLoader(
            jre21Path, loaderJar, instanceName,
            modsDir, cacheDir, versionsDir, configPath, logFilePath,
            [&](const std::string& line) {
                // 5.1 解析 [STATE] 行
                std::string param;
                LoaderState state = StateParser::parseState(line, param);
                if (state != LoaderState::UNKNOWN) {
                    std::cout << "[STATE] " << StateParser::toString(state);
                    if (!param.empty()) std::cout << " -> " << param;
                    std::cout << std::endl;

                    // 5.2 遇到 PLAN_READY 时，读取 rules
                    if (state == LoaderState::PLAN_READY) {
                        std::string rulesPath = cacheDir + "\\newfog-rules.json";
                        LoadRules rules;
                        if (RulesParser::load(rulesPath, rules)) {
                            Logger::instance().info(kLogModule, "启动计划读取成功: " + rules.scriptPath);
                        }
                    }
                } else {
                    // 5.3 普通日志转发
                    logFwd.forward(line);
                }
            });

        // 6. 处理加载器退出结果
        std::cout << "========== 加载器进程退出，退出码: " << result.exitCode << " ==========" << std::endl;

        CrashType crash = CrashDetector::detect(result.exitCode);
        if (crash != CrashType::NONE) {
            std::string reason = CrashAnalyzer::analyze(logFilePath);
            Logger::instance().error(kLogModule,
                "启动失败: " + CrashDetector::toString(crash));
            Logger::instance().error(kLogModule, "分析结论: " + reason);
            return static_cast<int>(result.exitCode);
        }

        Logger::instance().info(kLogModule, "游戏正常退出");
        return 0;
    }

}