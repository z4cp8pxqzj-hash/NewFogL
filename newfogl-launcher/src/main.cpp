#include <iostream>
#include <string>
#include <windows.h>

#include "core/Constants.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/Config.h"
#include "fs/FileUtil.h"
#include "fs/HardLink.h"
#include "fs/FileLock.h"
#include "fs/Junction.h"
#include "process/ProcessMonitor.h"
#include "process/ProcessLauncher.h"
#include "process/ProcessScanner.h"
#include "guardian/CrashDetector.h"
#include "ipc/StateParser.h"
#include "ipc/LogForwarder.h"
#include "guardian/CrashAnalyzer.h"
#include "resource/VersionChecker.h"
#include "resource/ResourceExtractor.h"
#include "instance/InstanceConfig.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "pack/PackManifest.h"
#include "pack/ManifestValidator.h"
#include "pack/PackExporter.h"
#include "pack/PackImporter.h"
#include "ipc/RulesParser.h"
#include "app/LaunchFlow.h"

/**
 * main.cpp - 启动器入口与自检分发
 *
 * 文档依据：04 号文档（启动器开发文档）13.1 节
 *
 * 职责：
 *   · 程序入口
 *   · 根据参数分发：--selftest 运行自检，或传递实例名给 LaunchFlow
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    bool verifyFileUtil(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        if (!FileUtil::exists(logsDir) || !FileUtil::isDirectory(logsDir)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: logsDir 不是目录");
            ok = false;
        }
        std::string testFile = logsDir + "\\fileutil-smoke.txt";
        std::string content  = "NewFogL FileUtil smoke test";
        if (!FileUtil::writeFile(testFile, content)) { ok = false; }
        if (!FileUtil::isFile(testFile)) { ok = false; }
        if (FileUtil::readFile(testFile) != content) { ok = false; }
        if (FileUtil::getFileSize(testFile) != content.size()) { ok = false; }

        std::vector<std::string> files = FileUtil::listFiles(logsDir);
        bool found = false;
        for (const auto& f : files) {
            if (f.find("fileutil-smoke.txt") != std::string::npos) { found = true; break; }
        }
        if (!found) { ok = false; }

        std::string copyFile = logsDir + "\\fileutil-smoke-copy.txt";
        if (!FileUtil::copyFile(testFile, copyFile) || !FileUtil::exists(copyFile)) { ok = false; }

        std::string srcSub = logsDir + "\\smoke-src";
        std::string dstSub = logsDir + "\\smoke-dst";
        FileUtil::createDirectories(srcSub);
        FileUtil::writeFile(srcSub + "\\a.txt", "a");
        if (!FileUtil::copyDirectory(srcSub, dstSub) || !FileUtil::exists(dstSub + "\\a.txt")) { ok = false; }

        FileUtil::deleteFile(testFile);
        FileUtil::deleteFile(copyFile);
        FileUtil::deleteDirectory(srcSub);
        FileUtil::deleteDirectory(dstSub);

        if (ok) { Logger::instance().info("Launcher", "FileUtil 12 个方法验证通过"); }
        return ok;
    }

    bool verifyHardLink(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string source  = logsDir + "\\hardlink-source.txt";
        std::string link    = logsDir + "\\hardlink-link.txt";
        std::string content = "NewFogL HardLink smoke test";
        FileUtil::deleteFile(source);
        FileUtil::deleteFile(link);
        if (!FileUtil::writeFile(source, content)) { return false; }
        if (!HardLink::createHardLink(source, link)) { ok = false; }
        if (!FileUtil::exists(link) || FileUtil::readFile(link) != content) { ok = false; }
        FileUtil::deleteFile(link);
        if (!FileUtil::exists(source)) { ok = false; }
        FileUtil::deleteFile(source);
        if (ok) { Logger::instance().info("Launcher", "HardLink 验证通过"); }
        return ok;
    }

    bool verifyFileLock(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string testFile = logsDir + "\\filelock-smoke.txt";
        FileUtil::deleteFile(testFile);
        if (!FileUtil::writeFile(testFile, "lock test")) { return false; }
        if (FileLock::isFileLocked(testFile)) { ok = false; }

        HANDLE h = CreateFileA(testFile.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (h == INVALID_HANDLE_VALUE) { FileUtil::deleteFile(testFile); return false; }

        if (!FileLock::isFileLocked(testFile)) { ok = false; }
        if (!FileLock::isDirectoryLocked(logsDir)) { ok = false; }
        CloseHandle(h);
        if (FileLock::isFileLocked(testFile)) { ok = false; }
        FileUtil::deleteFile(testFile);

        if (ok) { Logger::instance().info("Launcher", "FileLock 验证通过"); }
        return ok;
    }

    bool verifyJunction(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string realDir = logsDir + "\\junction-real";
        std::string juncDir = logsDir + "\\junction-link";
        std::string innerFile = realDir + "\\inside.txt";
        std::string content = "NewFogL Junction smoke test";

        if (Junction::isJunction(juncDir)) { RemoveDirectoryA(juncDir.c_str()); }
        FileUtil::deleteDirectory(realDir);

        if (!FileUtil::createDirectories(realDir) || !FileUtil::writeFile(innerFile, content)) { return false; }
        if (!Junction::createJunction(juncDir, realDir)) { FileUtil::deleteDirectory(realDir); return false; }
        if (!Junction::isJunction(juncDir)) { ok = false; }
        if (!Junction::isJunctionPointingTo(juncDir, realDir)) { ok = false; }
        if (Junction::isJunctionPointingTo(juncDir, logsDir)) { ok = false; }

        std::string throughLink = juncDir + "\\inside.txt";
        if (!FileUtil::exists(throughLink) || FileUtil::readFile(throughLink) != content) { ok = false; }
        if (!RemoveDirectoryA(juncDir.c_str())) { ok = false; }
        FileUtil::deleteDirectory(realDir);
        if (FileUtil::exists(innerFile)) { ok = false; }

        if (ok) { Logger::instance().info("Launcher", "Junction 验证通过"); }
        return ok;
    }

    bool verifyConfig(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string configPath = logsDir + "\\config-smoke.json";
        FileUtil::deleteFile(configPath);

        GlobalConfig cfg1 = Config::loadGlobal(configPath);
        if (cfg1.version != "1.0.0" || cfg1.ui.language != "zh-CN" || cfg1.java.defaultVersion != 17) { ok = false; }

        cfg1.ui.theme = "light";
        cfg1.ui.windowWidth = 1280;
        cfg1.download.maxThreads = 8;
        cfg1.logging.consoleFilter = {"Scanner", "Game"};
        Config::saveGlobal(configPath, cfg1);

        if (!FileUtil::exists(configPath)) { return false; }
        GlobalConfig cfg2 = Config::loadGlobal(configPath);
        if (cfg2.ui.theme != "light" || cfg2.ui.windowWidth != 1280 || cfg2.download.maxThreads != 8 || cfg2.logging.consoleFilter.size() != 2) { ok = false; }

        FileUtil::deleteFile(configPath);
        if (ok) { Logger::instance().info("Launcher", "Config 验证通过"); }
        return ok;
    }

    bool verifyProcessMonitor() {
        using namespace NewFogL;
        ProcessMonitor mon;
        DWORD selfPid = GetCurrentProcessId();
        mon.start(selfPid);
        if (!mon.isRunning() || mon.getPid() != selfPid) { mon.stop(); return false; }
        mon.stop();
        if (mon.isRunning() || mon.getPid() != 0) { return false; }
        Logger::instance().info("Launcher", "ProcessMonitor 验证通过");
        return true;
    }

    bool verifyProcessLauncher() {
        using namespace NewFogL;
        bool ok = true;
        {
            std::vector<std::string> lines;
            ProcessResult r = ProcessLauncher::executeAndWait("cmd.exe /c echo hello_newfogl", "", [&lines](const std::string& line) { lines.push_back(line); });
            if (r.exitCode != 0 || lines.size() != 1 || lines[0] != "hello_newfogl" || r.output.find("hello_newfogl") == std::string::npos) { ok = false; }
        }
        {
            std::vector<std::string> lines;
            ProcessLauncher::executeAndWait("cmd.exe /c \"echo line1 & echo line2 & echo line3\"", "", [&lines](const std::string& line) { lines.push_back(line); });
            if (lines.size() != 3) { ok = false; }
        }
        {
            ProcessResult r = ProcessLauncher::executeAndWait("cmd.exe /c exit 42", "", nullptr);
            if (r.exitCode != 42) { ok = false; }
        }
        if (ok) { Logger::instance().info("Launcher", "ProcessLauncher 验证通过"); }
        return ok;
    }

    bool verifyCrashDetector() {
        using namespace NewFogL;
        bool ok = true;
        struct Case { unsigned long code; CrashType expected; };
        const Case cases[] = {
            {0, CrashType::NONE}, {1, CrashType::PREFLIGHT_FAILED}, {2, CrashType::RESOLVE_FAILED},
            {3, CrashType::DEPLOY_FAILED}, {4, CrashType::SANDBOX_FAILED}, {5, CrashType::INTERNAL_ERROR},
            {6, CrashType::PARAM_ERROR}, {7, CrashType::GAME_LAUNCH_FAILED}, {99, CrashType::UNKNOWN}, {0xFFFFFFFF, CrashType::UNKNOWN}
        };
        for (const auto& c : cases) {
            if (CrashDetector::detect(c.code) != c.expected) { ok = false; }
            if (CrashDetector::toString(c.expected).empty()) { ok = false; }
        }
        if (ok) { Logger::instance().info("Launcher", "CrashDetector 验证通过"); }
        return ok;
    }

    bool verifyProcessScanner() {
        using namespace NewFogL;
        std::vector<unsigned long> pids = ProcessScanner::findJavaProcesses();
        bool has = ProcessScanner::hasJavaProcess();
        if (has != !pids.empty()) { return false; }
        for (unsigned long pid : pids) { if (pid == 0) { return false; } }
        Logger::instance().info("Launcher", "ProcessScanner 验证通过");
        return true;
    }

    bool verifyStateParser() {
        using namespace NewFogL;
        struct Case { const char* line; LoaderState expected; const char* expectedParam; };
        const Case cases[] = {
            {"[STATE] SCAN_START", LoaderState::SCAN_START, ""},
            {"[STATE] SCAN_DONE 47", LoaderState::SCAN_DONE, "47"},
            {"[STATE] PREFLIGHT_DONE PASS", LoaderState::PREFLIGHT_DONE, "PASS"},
            {"[STATE] ABORT 多版本拦截", LoaderState::ABORT, "多版本拦截"},
            {"[2026-10-15] [INFO] [Scanner]", LoaderState::UNKNOWN, ""},
            {"", LoaderState::UNKNOWN, ""},
            {"[STATE]", LoaderState::UNKNOWN, ""},
            {"[STATE]X", LoaderState::UNKNOWN, ""},
        };
        for (const auto& c : cases) {
            std::string param;
            if (StateParser::parseState(c.line, param) != c.expected || param != c.expectedParam) { return false; }
        }
        Logger::instance().info("Launcher", "StateParser 验证通过");
        return true;
    }

    bool verifyLogForwarder() {
        using namespace NewFogL;
        LogForwarder fwd;
        std::vector<std::string> got;
        fwd.setUiCallback([&got](const std::string& line) { got.push_back(line); });
        fwd.forward("[2026-10-15] [INFO] [Scanner] 开始");
        if (got.size() != 1) { return false; }
        fwd.forward("[STATE] SCAN_START");
        if (got.size() != 1) { return false; }
        fwd.forward("随便一行");
        if (got.size() != 2 || got[1] != "随便一行") { return false; }
        Logger::instance().info("Launcher", "LogForwarder 验证通过");
        return true;
    }

    bool verifyRulesParser(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string path = logsDir + "\\rules-smoke.json";
        std::string validJson = R"({
            "instanceName": "测试实例", "gameVersion": "1.20.1", "loader": "forge",
            "loaderVersion": "47.4.26", "javaVersion": 17, "javaPath": "runtime\\jre-17\\bin\\java.exe",
            "scriptPath": "NewFogL\\scripts\\测试实例.bat", "sandboxes": [ {}, {} ],
            "loadOrder": [ "F-001", "B-002" ], "cycleGroups": []
        })";
        FileUtil::writeFile(path, validJson);
        LoadRules rules;
        if (!RulesParser::load(path, rules)) { ok = false; }
        else if (rules.instanceName != "测试实例" || rules.scriptPath != "NewFogL\\scripts\\测试实例.bat" || rules.sandboxCount != 2) { ok = false; }
        
        FileUtil::writeFile(path, R"({"gameVersion": "1.20.1", "instanceName": "无脚本"})");
        if (RulesParser::load(path, rules)) { ok = false; }
        
        FileUtil::deleteFile(path);
        if (ok) { Logger::instance().info("Launcher", "RulesParser 验证通过"); }
        return ok;
    }

    bool verifyCrashAnalyzer(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string path = logsDir + "\\crash-smoke.log";
        FileUtil::writeFile(path, "java.lang.OutOfMemoryError: Java heap space");
        if (CrashAnalyzer::analyze(path).find("内存不足") == std::string::npos) { ok = false; }
        FileUtil::deleteFile(path);
        if (CrashAnalyzer::analyze(path) != CrashAnalyzer::fallbackMessage()) { ok = false; }
        if (ok) { Logger::instance().info("Launcher", "CrashAnalyzer 验证通过"); }
        return ok;
    }

    bool verifyVersionChecker() {
        using namespace NewFogL;
        bool ok = true;
        std::string path = VersionChecker::getVersionFilePath();
        if (path.empty()) { return false; }
        FileUtil::deleteFile(path);
        if (!VersionChecker::needsReExtract()) { ok = false; }
        if (!VersionChecker::writeVersionFile(VERSION, "2026-10-17T00:00:00Z", RESOURCE_VERSION)) { return false; }
        if (VersionChecker::needsReExtract()) { ok = false; }
        if (ok) { Logger::instance().info("Launcher", "VersionChecker 验证通过"); }
        return ok;
    }

    bool verifyInstanceConfig(const std::string& logsDir) {
        using namespace NewFogL;
        bool ok = true;
        std::string path = logsDir + "\\inst-smoke.json";
        FileUtil::deleteFile(path);
        InstanceConfig c1 = InstanceConfigIO::load(path);
        if (c1.gameVersion != "1.20.1" || c1.javaVersion != 17) { ok = false; }
        c1.instanceName = "测试";
        if (!InstanceConfigIO::save(path, c1)) { return false; }
        InstanceConfig c2 = InstanceConfigIO::load(path);
        if (c2.instanceName != "测试") { ok = false; }
        FileUtil::deleteFile(path);
        if (ok) { Logger::instance().info("Launcher", "InstanceConfig 验证通过"); }
        return ok;
    }

    bool verifyInstanceManager() {
        using namespace NewFogL;
        const std::string testName = "__smoke_test__";
        bool ok = true;
        InstanceManager::remove(testName);
        if (InstanceManager::exists(testName)) { return false; }
        if (!InstanceManager::createInstanceDirectories(testName)) { return false; }
        InstanceConfig cfg; cfg.instanceName = testName;
        if (!InstanceManager::save(cfg)) { return false; }
        if (!InstanceManager::exists(testName)) { ok = false; }
        InstanceManager::remove(testName);
        if (ok) { Logger::instance().info("Launcher", "InstanceManager 验证通过"); }
        return ok;
    }

    bool verifyJunctionSync() {
        using namespace NewFogL;
        const std::string testName = "__smoke_junc__";
        bool ok = true;
        InstanceManager::remove(testName);
        InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg; cfg.instanceName = testName;
        InstanceManager::save(cfg);
        if (!JunctionSync::syncAll(testName)) { return false; }
        std::string modsTarget = PathResolver::getInstanceDir(testName) + "\\mods";
        std::string modsSource = PathResolver::getInstanceCacheDir(testName) + "\\mods";
        if (!Junction::isJunctionPointingTo(modsTarget, modsSource)) { ok = false; }
        InstanceManager::remove(testName);
        if (ok) { Logger::instance().info("Launcher", "JunctionSync 验证通过"); }
        return ok;
    }

    bool verifyPackManifest() {
        using namespace NewFogL;
        PackManifest m;
        return (m.formatVersion == 1 && m.javaVersion == 17);
    }

    bool verifyManifestValidator() {
        using namespace NewFogL;
        PackManifest base;
        base.formatVersion = 1; base.gameVersion = "1.20.1"; base.loader = "forge";
        std::string err;
        return ManifestValidator::validate(base, err);
    }

    bool verifyPackExporter(const std::string& logsDir) {
        using namespace NewFogL;
        const std::string testName = "__smoke_export__";
        std::string nfpPath = logsDir + "\\test_export.nfp";
        InstanceManager::remove(testName);
        InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg; cfg.instanceName = testName; cfg.loader = "fabric";
        InstanceManager::save(cfg);
        std::string modsDeployed = PathResolver::getInstanceCacheDir(testName) + "\\mods-deployed";
        FileUtil::createDirectories(modsDeployed);
        FileUtil::writeFile(modsDeployed + "\\dummy.jar", "fake");
        ExportOptions opt; opt.packName = "test";
        ExportResult res = PackExporter::exportPack(testName, nfpPath, opt, nullptr);
        bool ok = res.success && FileUtil::exists(nfpPath);
        FileUtil::deleteFile(nfpPath);
        InstanceManager::remove(testName);
        return ok;
    }

    bool verifyPackImporter(const std::string& logsDir) {
        using namespace NewFogL;
        const std::string testName = "__smoke_import__";
        std::string nfpPath = logsDir + "\\test_import.nfp";
        InstanceManager::remove(testName);
        InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg; cfg.instanceName = testName; cfg.loader = "fabric"; cfg.loaderVersion = "0.15.11";
        InstanceManager::save(cfg);
        ExportOptions eOpt; eOpt.packName = "test";
        PackExporter::exportPack(testName, nfpPath, eOpt, nullptr);
        InstanceManager::remove(testName);
        
        ImportOptions iOpt; iOpt.sourceNfpPath = nfpPath; iOpt.targetInstanceName = testName;
        ImportResult res = PackImporter::importPack(iOpt, nullptr);
        bool ok = res.success && InstanceManager::exists(testName);
        FileUtil::deleteFile(nfpPath);
        InstanceManager::remove(testName);
        return ok;
    }

    bool verifyResourceExtractor(const std::string& logsDir) {
        using namespace NewFogL;
        const std::string testName = "__smoke_res__";
        std::string mockSource = logsDir + "\\mock_res";
        FileUtil::deleteDirectory(mockSource);
        FileUtil::createDirectories(mockSource + "\\minecraft\\1.20.1");
        FileUtil::writeFile(mockSource + "\\minecraft\\1.20.1\\1.20.1.jar", "fake");
        InstanceManager::remove(testName);
        InstanceManager::createInstanceDirectories(testName);
        ResourceExtractor::extractGameResources(testName, mockSource);
        bool ok = FileUtil::exists(PathResolver::getInstanceDir(testName) + "\\1.20.1.jar");
        FileUtil::deleteDirectory(mockSource);
        InstanceManager::remove(testName);
        return ok;
    }

    /**
     * 运行所有自检
     */
    int runSelftests() {
        using namespace NewFogL;
        std::string logsDir = PathResolver::getLogsDir();
        std::string logPath = logsDir + "\\launcher.log";

        if (!FileUtil::createDirectories(logsDir)) { return 1; }
        Logger::instance().init(logPath, true);

        Logger::instance().info("Launcher", "NewFogL Launcher v1.0.0 启动 (自检模式)");
        Logger::instance().info("Launcher", std::string("游戏版本: ") + GAME_VERSION);

        if (verifyFileUtil(logsDir))          std::cout << "FileUtil 验证: 通过" << std::endl; else std::cout << "FileUtil 验证: 失败" << std::endl;
        if (verifyHardLink(logsDir))          std::cout << "HardLink 验证: 通过" << std::endl; else std::cout << "HardLink 验证: 失败" << std::endl;
        if (verifyFileLock(logsDir))          std::cout << "FileLock 验证: 通过" << std::endl; else std::cout << "FileLock 验证: 失败" << std::endl;
        if (verifyJunction(logsDir))          std::cout << "Junction 验证: 通过" << std::endl; else std::cout << "Junction 验证: 失败" << std::endl;
        if (verifyConfig(logsDir))            std::cout << "Config 验证: 通过" << std::endl; else std::cout << "Config 验证: 失败" << std::endl;
        if (verifyProcessMonitor())           std::cout << "ProcessMonitor 验证: 通过" << std::endl; else std::cout << "ProcessMonitor 验证: 失败" << std::endl;
        if (verifyProcessLauncher())          std::cout << "ProcessLauncher 验证: 通过" << std::endl; else std::cout << "ProcessLauncher 验证: 失败" << std::endl;
        if (verifyCrashDetector())            std::cout << "CrashDetector 验证: 通过" << std::endl; else std::cout << "CrashDetector 验证: 失败" << std::endl;
        if (verifyProcessScanner())           std::cout << "ProcessScanner 验证: 通过" << std::endl; else std::cout << "ProcessScanner 验证: 失败" << std::endl;
        if (verifyStateParser())              std::cout << "StateParser 验证: 通过" << std::endl; else std::cout << "StateParser 验证: 失败" << std::endl;
        if (verifyLogForwarder())             std::cout << "LogForwarder 验证: 通过" << std::endl; else std::cout << "LogForwarder 验证: 失败" << std::endl;
        if (verifyRulesParser(logsDir))       std::cout << "RulesParser 验证: 通过" << std::endl; else std::cout << "RulesParser 验证: 失败" << std::endl;
        if (verifyCrashAnalyzer(logsDir))     std::cout << "CrashAnalyzer 验证: 通过" << std::endl; else std::cout << "CrashAnalyzer 验证: 失败" << std::endl;
        if (verifyVersionChecker())           std::cout << "VersionChecker 验证: 通过" << std::endl; else std::cout << "VersionChecker 验证: 失败" << std::endl;
        if (verifyInstanceConfig(logsDir))    std::cout << "InstanceConfig 验证: 通过" << std::endl; else std::cout << "InstanceConfig 验证: 失败" << std::endl;
        if (verifyInstanceManager())          std::cout << "InstanceManager 验证: 通过" << std::endl; else std::cout << "InstanceManager 验证: 失败" << std::endl;
        if (verifyJunctionSync())             std::cout << "JunctionSync 验证: 通过" << std::endl; else std::cout << "JunctionSync 验证: 失败" << std::endl;
        if (verifyPackManifest())             std::cout << "PackManifest 验证: 通过" << std::endl; else std::cout << "PackManifest 验证: 失败" << std::endl;
        if (verifyManifestValidator())        std::cout << "ManifestValidator 验证: 通过" << std::endl; else std::cout << "ManifestValidator 验证: 失败" << std::endl;
        if (verifyPackExporter(logsDir))      std::cout << "PackExporter 验证: 通过" << std::endl; else std::cout << "PackExporter 验证: 失败" << std::endl;
        if (verifyPackImporter(logsDir))      std::cout << "PackImporter 验证: 通过" << std::endl; else std::cout << "PackImporter 验证: 失败" << std::endl;
        if (verifyResourceExtractor(logsDir)) std::cout << "ResourceExtractor 验证: 通过" << std::endl; else std::cout << "ResourceExtractor 验证: 失败" << std::endl;

        Logger::instance().close();
        return 0;
    }

}

/**
 * 程序入口
 *
 * 文档依据：04 号文档 13.1 节 阶段0：初始化
 *
 * @return 0 表示成功；1 表示初始化失败
 */
int main(int argc, char** argv) {
    using namespace NewFogL;

    std::string logsDir = PathResolver::getLogsDir();
    if (!FileUtil::createDirectories(logsDir)) return 1;
    Logger::instance().init(logsDir + "\\launcher.log", true);

    if (argc >= 2) {
        std::string arg = argv[1];
        if (arg == "--selftest") {
            return runSelftests();
        }
        return LaunchFlow::run(arg);
    }

    std::cout << "NewFogL Launcher v1.0.0" << std::endl;
    std::cout << "用法:" << std::endl;
    std::cout << "  NewFogL.exe --selftest       运行所有模块自检" << std::endl;
    std::cout << "  NewFogL.exe <实例名>         启动指定实例" << std::endl;
    
    Logger::instance().close();
    return 0;
}