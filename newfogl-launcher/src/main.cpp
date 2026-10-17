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
#include "instance/InstanceConfig.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "pack/PackManifest.h"
#include "pack/ManifestValidator.h"
#include "pack/PackExporter.h"
#include "pack/PackImporter.h"
#include "ipc/RulesParser.h"

/**
 * main.cpp - 启动器入口
 *
 * 文档依据：04 号文档（启动器开发文档）13.1 节
 *
 * 职责：
 *   · 程序入口
 *   · 当前阶段：验证 core + fs + process + guardian + ipc + resource + instance + pack 层
 *   · 后续阶段：扩展为完整的 13 阶段启动流程
 *
 * 不负责：
 *   · UI 交互（由 ui 层负责）
 *   · 加载器进程管理（由 process 层负责）
 *   · 实例管理（由 instance 层负责）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    bool verifyFileUtil(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        if (!FileUtil::exists(logsDir) || !FileUtil::isDirectory(logsDir)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: logsDir 不是目录");
            ok = false;
        }

        std::string testFile = logsDir + "\\fileutil-smoke.txt";
        std::string content  = "NewFogL FileUtil smoke test";

        if (!FileUtil::writeFile(testFile, content)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: writeFile");
            ok = false;
        }
        if (!FileUtil::isFile(testFile)) {
            Logger::instance().error("Launcher", "FileUtil 验证失败: isFile");
            ok = false;
        }
        if (FileUtil::readFile(testFile) != content) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: readFile");
            ok = false;
        }
        if (FileUtil::getFileSize(testFile) != content.size()) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: getFileSize");
            ok = false;
        }

        std::vector<std::string> files = FileUtil::listFiles(logsDir);
        bool found = false;
        for (const auto& f : files) {
            if (f.find("fileutil-smoke.txt") != std::string::npos) {
                found = true;
                break;
            }
        }
        if (!found) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: listFiles");
            ok = false;
        }

        std::string copyFile = logsDir + "\\fileutil-smoke-copy.txt";
        if (!FileUtil::copyFile(testFile, copyFile)
            || !FileUtil::exists(copyFile)) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyFile");
            ok = false;
        }

        std::string srcSub = logsDir + "\\smoke-src";
        std::string dstSub = logsDir + "\\smoke-dst";
        FileUtil::createDirectories(srcSub);
        FileUtil::writeFile(srcSub + "\\a.txt", "a");

        if (!FileUtil::copyDirectory(srcSub, dstSub)
            || !FileUtil::exists(dstSub + "\\a.txt")) {
            Logger::instance().error("Launcher",
                "FileUtil 验证失败: copyDirectory");
            ok = false;
        }

        FileUtil::deleteFile(testFile);
        FileUtil::deleteFile(copyFile);
        FileUtil::deleteDirectory(srcSub);
        FileUtil::deleteDirectory(dstSub);

        if (ok) {
            Logger::instance().info("Launcher",
                "FileUtil 12 个方法验证通过");
        }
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

        if (!FileUtil::writeFile(source, content)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 无法创建源文件");
            return false;
        }

        if (!HardLink::createHardLink(source, link)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: createHardLink");
            ok = false;
        }

        if (!FileUtil::exists(link)
            || FileUtil::readFile(link) != content) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 链接内容不符");
            ok = false;
        }

        FileUtil::deleteFile(link);
        if (!FileUtil::exists(source)) {
            Logger::instance().error("Launcher",
                "HardLink 验证失败: 删除链接后源也没了");
            ok = false;
        }

        FileUtil::deleteFile(source);

        if (ok) {
            Logger::instance().info("Launcher", "HardLink 验证通过");
        }
        return ok;
    }

    bool verifyFileLock(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string testFile = logsDir + "\\filelock-smoke.txt";
        FileUtil::deleteFile(testFile);

        if (!FileUtil::writeFile(testFile, "lock test")) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 无法创建测试文件");
            return false;
        }

        if (FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 空闲文件被误判为占用");
            ok = false;
        }

        HANDLE h = CreateFileA(
            testFile.c_str(),
            GENERIC_READ,
            FILE_SHARE_READ,
            nullptr,
            OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL,
            nullptr);

        if (h == INVALID_HANDLE_VALUE) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 无法打开测试文件（准备阶段）");
            FileUtil::deleteFile(testFile);
            return false;
        }

        if (!FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 占用文件未被检测到");
            ok = false;
        }
        if (!FileLock::isDirectoryLocked(logsDir)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 目录含被占用文件却返回 false");
            ok = false;
        }

        CloseHandle(h);

        if (FileLock::isFileLocked(testFile)) {
            Logger::instance().error("Launcher",
                "FileLock 验证失败: 释放后仍被判为占用");
            ok = false;
        }

        FileUtil::deleteFile(testFile);

        if (ok) {
            Logger::instance().info("Launcher", "FileLock 验证通过");
        }
        return ok;
    }

    bool verifyJunction(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string realDir = logsDir + "\\junction-real";
        std::string juncDir = logsDir + "\\junction-link";
        std::string innerFile = realDir + "\\inside.txt";
        std::string content = "NewFogL Junction smoke test";

        if (Junction::isJunction(juncDir)) {
            RemoveDirectoryA(juncDir.c_str());
        }
        FileUtil::deleteDirectory(realDir);

        if (!FileUtil::createDirectories(realDir)
            || !FileUtil::writeFile(innerFile, content)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: 无法准备源目录");
            return false;
        }

        if (!Junction::createJunction(juncDir, realDir)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: createJunction 返回 false");
            FileUtil::deleteDirectory(realDir);
            return false;
        }

        if (!Junction::isJunction(juncDir)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: isJunction 返回 false");
            ok = false;
        }
        if (!Junction::isJunctionPointingTo(juncDir, realDir)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: isJunctionPointingTo 返回 false");
            ok = false;
        }
        if (Junction::isJunctionPointingTo(juncDir, logsDir)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: 指向错目标却返回 true");
            ok = false;
        }

        std::string throughLink = juncDir + "\\inside.txt";
        if (!FileUtil::exists(throughLink)
            || FileUtil::readFile(throughLink) != content) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: 无法通过 Junction 读到源文件");
            ok = false;
        }

        if (!RemoveDirectoryA(juncDir.c_str())) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: 清理 Junction 失败");
            ok = false;
        }
        FileUtil::deleteDirectory(realDir);

        if (FileUtil::exists(innerFile)) {
            Logger::instance().error("Launcher",
                "Junction 验证失败: 清理未彻底");
            ok = false;
        }

        if (ok) {
            Logger::instance().info("Launcher", "Junction 验证通过");
        }
        return ok;
    }

    bool verifyConfig(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        std::string configPath = logsDir + "\\config-smoke.json";
        FileUtil::deleteFile(configPath);

        GlobalConfig cfg1 = Config::loadGlobal(configPath);
        if (cfg1.version != "1.0.0"
            || cfg1.ui.language != "zh-CN"
            || cfg1.java.defaultVersion != 17) {
            Logger::instance().error("Launcher",
                "Config 验证失败: 默认值不正确");
            ok = false;
        }

        cfg1.ui.theme        = "light";
        cfg1.ui.windowWidth  = 1280;
        cfg1.download.maxThreads = 8;
        cfg1.logging.consoleFilter = {"Scanner", "Game"};

        Config::saveGlobal(configPath, cfg1);

        if (!FileUtil::exists(configPath)) {
            Logger::instance().error("Launcher",
                "Config 验证失败: saveGlobal 后文件不存在");
            return false;
        }

        GlobalConfig cfg2 = Config::loadGlobal(configPath);
        if (cfg2.ui.theme != "light"
            || cfg2.ui.windowWidth != 1280
            || cfg2.download.maxThreads != 8
            || cfg2.logging.consoleFilter.size() != 2) {
            Logger::instance().error("Launcher",
                "Config 验证失败: 读回值与写入值不一致");
            ok = false;
        }

        FileUtil::deleteFile(configPath);

        if (ok) {
            Logger::instance().info("Launcher", "Config 验证通过");
        }
        return ok;
    }

    bool verifyProcessMonitor() {
        using namespace NewFogL;

        ProcessMonitor mon;
        DWORD selfPid = GetCurrentProcessId();

        mon.start(selfPid);

        bool running = mon.isRunning();
        DWORD gotPid = mon.getPid();

        if (!running) {
            Logger::instance().error("Launcher",
                "ProcessMonitor 验证失败: 自己明明是活的却报未运行");
            mon.stop();
            return false;
        }
        if (gotPid != selfPid) {
            Logger::instance().error("Launcher",
                "ProcessMonitor 验证失败: PID 不匹配");
            mon.stop();
            return false;
        }

        mon.stop();
        if (mon.isRunning()) {
            Logger::instance().error("Launcher",
                "ProcessMonitor 验证失败: stop 后仍报告运行中");
            return false;
        }
        if (mon.getPid() != 0) {
            Logger::instance().error("Launcher",
                "ProcessMonitor 验证失败: stop 后 PID 未清零");
            return false;
        }

        Logger::instance().info("Launcher", "ProcessMonitor 验证通过");
        return true;
    }

    /**
     * 验证 CrashDetector 的退出码映射
     *
     * 文档依据：04 号文档 8.1 节
     *
     * @return 全部通过返回 true
     */
    bool verifyCrashDetector() {
        using namespace NewFogL;

        bool ok = true;

        struct Case {
            unsigned long code;
            CrashType     expected;
        };
        const Case cases[] = {
            {0,  CrashType::NONE},
            {1,  CrashType::PREFLIGHT_FAILED},
            {2,  CrashType::RESOLVE_FAILED},
            {3,  CrashType::DEPLOY_FAILED},
            {4,  CrashType::SANDBOX_FAILED},
            {5,  CrashType::INTERNAL_ERROR},
            {6,  CrashType::PARAM_ERROR},
            {7,  CrashType::GAME_LAUNCH_FAILED},
            {99, CrashType::UNKNOWN},
            {0xFFFFFFFF, CrashType::UNKNOWN},
        };

        for (const auto& c : cases) {
            CrashType got = CrashDetector::detect(c.code);
            if (got != c.expected) {
                Logger::instance().error("Launcher",
                    "CrashDetector 验证失败: 退出码 "
                    + std::to_string(c.code)
                    + " 期望 " + CrashDetector::toString(c.expected)
                    + " 实际 " + CrashDetector::toString(got));
                ok = false;
            }
        }

        for (const auto& c : cases) {
            std::string name = CrashDetector::toString(c.expected);
            if (name.empty()) {
                Logger::instance().error("Launcher",
                    "CrashDetector 验证失败: toString 返回空");
                ok = false;
            }
        }

        if (ok) {
            Logger::instance().info("Launcher", "CrashDetector 验证通过");
        }
        return ok;
    }

    /**
     * 验证 ProcessLauncher 的进程拉起与 stdout 捕获
     *
     * 文档依据：04 号文档 7.1 节
     *
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 用 cmd.exe 做靶子，不依赖 Java 环境
     *   · 测三种场景：单行输出 / 多行输出 / 非零退出码
     */
    bool verifyProcessLauncher() {
        using namespace NewFogL;

        bool ok = true;

        // ---- 1. 单行输出 ----
        {
            std::vector<std::string> lines;
            ProcessResult r = ProcessLauncher::executeAndWait(
                "cmd.exe /c echo hello_newfogl",
                "",
                [&lines](const std::string& line) {
                    lines.push_back(line);
                });

            if (r.exitCode != 0) {
                Logger::instance().error("Launcher",
                    "ProcessLauncher 验证失败: echo 退出码非 0");
                ok = false;
            }
            if (lines.size() != 1 || lines[0] != "hello_newfogl") {
                Logger::instance().error("Launcher",
                    "ProcessLauncher 验证失败: 单行输出不对");
                ok = false;
            }
            if (r.output.find("hello_newfogl") == std::string::npos) {
                Logger::instance().error("Launcher",
                    "ProcessLauncher 验证失败: output 未包含内容");
                ok = false;
            }
        }

        // ---- 2. 多行输出 ----
        {
            std::vector<std::string> lines;
            ProcessResult r = ProcessLauncher::executeAndWait(
                "cmd.exe /c \"echo line1 & echo line2 & echo line3\"",
                "",
                [&lines](const std::string& line) {
                    lines.push_back(line);
                });

            if (lines.size() != 3) {
                Logger::instance().error("Launcher",
                    "ProcessLauncher 验证失败: 多行输出行数不对 ("
                    + std::to_string(lines.size()) + ")");
                ok = false;
            }
        }

        // ---- 3. 非零退出码 ----
        {
            ProcessResult r = ProcessLauncher::executeAndWait(
                "cmd.exe /c exit 42",
                "",
                nullptr);

            if (r.exitCode != 42) {
                Logger::instance().error("Launcher",
                    "ProcessLauncher 验证失败: 退出码不是 42 ("
                    + std::to_string(r.exitCode) + ")");
                ok = false;
            }
        }

        if (ok) {
            Logger::instance().info("Launcher", "ProcessLauncher 验证通过");
        }
        return ok;
    }

    /**
     * 验证 ProcessScanner 的 java 进程扫描
     *
     * 文档依据：04 号文档 7.4 节
     *
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 无法断言"一定有/没有 java 进程"（取决于运行环境）
     *   · 只验证：调用不崩、两个方法结果一致、PID 非 0
     */
    bool verifyProcessScanner() {
        using namespace NewFogL;

        std::vector<unsigned long> pids = ProcessScanner::findJavaProcesses();
        bool has = ProcessScanner::hasJavaProcess();

        if (has != !pids.empty()) {
            Logger::instance().error("Launcher",
                "ProcessScanner 验证失败: 两个方法结果不一致");
            return false;
        }

        for (unsigned long pid : pids) {
            if (pid == 0) {
                Logger::instance().error("Launcher",
                    "ProcessScanner 验证失败: 出现 PID 0");
                return false;
            }
        }

        Logger::instance().info("Launcher",
            "ProcessScanner 验证通过，扫描到 "
            + std::to_string(pids.size()) + " 个 java.exe");
        return true;
    }

    /**
     * 验证 StateParser 的 [STATE] 行解析
     *
     * 文档依据：04 号文档 10.2 节
     *
     * @return 全部通过返回 true
     */
    bool verifyStateParser() {
        using namespace NewFogL;

        struct Case {
            const char* line;
            LoaderState expected;
            const char* expectedParam;
        };
        const Case cases[] = {
            {"[STATE] SCAN_START",                LoaderState::SCAN_START,      ""},
            {"[STATE] SCAN_DONE 47",              LoaderState::SCAN_DONE,       "47"},
            {"[STATE] PREFLIGHT_START",           LoaderState::PREFLIGHT_START, ""},
            {"[STATE] PREFLIGHT_DONE PASS",       LoaderState::PREFLIGHT_DONE,  "PASS"},
            {"[STATE] RESOLVE_START",             LoaderState::RESOLVE_START,   ""},
            {"[STATE] RESOLVE_DONE PASS",         LoaderState::RESOLVE_DONE,    "PASS"},
            {"[STATE] DEPLOY_START",              LoaderState::DEPLOY_START,    ""},
            {"[STATE] DEPLOY_DONE 47",            LoaderState::DEPLOY_DONE,     "47"},
            {"[STATE] SANDBOX_START",             LoaderState::SANDBOX_START,   ""},
            {"[STATE] SANDBOX_DONE PASS",         LoaderState::SANDBOX_DONE,    "PASS"},
            {"[STATE] PLAN_READY D:\\MC\\x.bat",  LoaderState::PLAN_READY,      "D:\\MC\\x.bat"},
            {"[STATE] ABORT 多版本拦截",           LoaderState::ABORT,           "多版本拦截"},
            {"[STATE] SCAN_DONE 47\r",            LoaderState::SCAN_DONE,       "47"},
            {"[STATE] SCAN_DONE",                 LoaderState::SCAN_DONE,       ""},
            {"[2026-10-15 14:30:01] [INFO] [Scanner] 开始扫描",
                                                  LoaderState::UNKNOWN,         ""},
            {"",                                  LoaderState::UNKNOWN,         ""},
            {"[STATE]",                           LoaderState::UNKNOWN,         ""},
            {"[STATE]X",                          LoaderState::UNKNOWN,         ""},
            {"[STATE] NOT_A_STAGE 1",             LoaderState::UNKNOWN,         ""},
        };

        for (const auto& c : cases) {
            std::string param;
            LoaderState got = StateParser::parseState(c.line, param);
            if (got != c.expected || param != c.expectedParam) {
                Logger::instance().error("Launcher",
                    std::string("StateParser 验证失败: 输入 \"") + c.line
                    + "\" 期望 " + StateParser::toString(c.expected)
                    + "/" + c.expectedParam
                    + " 实际 " + StateParser::toString(got)
                    + "/" + param);
                return false;
            }
        }

        for (const auto& c : cases) {
            if (StateParser::toString(c.expected).empty()) {
                Logger::instance().error("Launcher",
                    "StateParser 验证失败: toString 返回空");
                return false;
            }
        }

        Logger::instance().info("Launcher", "StateParser 验证通过");
        return true;
    }

    /**
     * 验证 LogForwarder 的转发与 [STATE] 跳过
     *
     * 文档依据：04 号文档 10.3 节
     *
     * @return 全部通过返回 true
     */
    bool verifyLogForwarder() {
        using namespace NewFogL;

        LogForwarder fwd;
        std::vector<std::string> got;

        fwd.setUiCallback([&got](const std::string& line) {
            got.push_back(line);
        });

        // ---- 1. 日志行应被转发 ----
        fwd.forward("[2026-10-15 14:30:01] [INFO] [Scanner] 开始扫描");
        if (got.size() != 1) {
            Logger::instance().error("Launcher",
                "LogForwarder 验证失败: 日志行未转发");
            return false;
        }

        // ---- 2. [STATE] 行应被跳过 ----
        fwd.forward("[STATE] SCAN_START");
        if (got.size() != 1) {
            Logger::instance().error("Launcher",
                "LogForwarder 验证失败: [STATE] 行被误转发");
            return false;
        }

        // ---- 3. 其他行原样转发 ----
        fwd.forward("随便一行");
        if (got.size() != 2 || got[1] != "随便一行") {
            Logger::instance().error("Launcher",
                "LogForwarder 验证失败: 其他行未转发");
            return false;
        }

        // ---- 4. 以 [STATE] 开头的畸形行同样按状态行跳过 ----
        // 文档依据：02 号接口文档 4.7 节
        // "以 [STATE] 开头的行"一律归状态行，不看前缀后是否跟空白
        fwd.forward("[STATE]X 伪状态行");
        if (got.size() != 2) {
            Logger::instance().error("Launcher",
                "LogForwarder 验证失败: 以 [STATE] 开头的行未被跳过");
            return false;
        }

        // ---- 5. 未设回调时不应崩 ----
        LogForwarder bare;
        bare.forward("[INFO] 无人接收");
        bare.forward("[STATE] SCAN_START");

        Logger::instance().info("Launcher", "LogForwarder 验证通过");
        return true;
    }

    /**
     * 验证 CrashAnalyzer 的关键词匹配
     *
     * 文档依据：04 号文档 8.2 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyCrashAnalyzer(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;

        struct Case {
            const char* content;
            const char* expectContains;
        };
        const Case cases[] = {
            {"java.lang.OutOfMemoryError: Java heap space",          "内存不足"},
            {"java.lang.NoClassDefFoundError: com/foo/Bar",          "缺少依赖库"},
            {"org.spongepowered.asm.mixin.MixinApplyError: boom",    "Mixin"},
            {"[ERROR] [PreFlight] 依赖缺失: create 需要 flywheel",   "缺少依赖"},
            {"[INFO] [Scanner] 扫描到 47 个模组",                    ""},
        };

        int idx = 0;
        for (const auto& c : cases) {
            std::string path = logsDir + "\\crashanalyzer-smoke-"
                             + std::to_string(idx++) + ".log";
            FileUtil::writeFile(path, c.content);

            std::string got = CrashAnalyzer::analyze(path);
            FileUtil::deleteFile(path);

            if (got.empty()) {
                Logger::instance().error("Launcher",
                    "CrashAnalyzer 验证失败: 返回空串");
                ok = false;
                continue;
            }
            if (c.expectContains[0] != '\0'
                && got.find(c.expectContains) == std::string::npos) {
                Logger::instance().error("Launcher",
                    std::string("CrashAnalyzer 验证失败: 期望包含 \"")
                    + c.expectContains + "\" 实际 \"" + got + "\"");
                ok = false;
            }
        }

        // ---- 文件不存在：应返回兜底文案 ----
        std::string missing = logsDir + "\\crashanalyzer-missing.log";
        FileUtil::deleteFile(missing);
        if (CrashAnalyzer::analyze(missing)
            != CrashAnalyzer::fallbackMessage()) {
            Logger::instance().error("Launcher",
                "CrashAnalyzer 验证失败: 文件不存在时未返回兜底文案");
            ok = false;
        }

        // ---- 只扫末尾 100 行：关键词在第 1 行、文件共 150 行 → 不应命中 ----
        {
            std::string path = logsDir + "\\crashanalyzer-window.log";
            std::string body = "java.lang.OutOfMemoryError\n";
            for (int i = 0; i < 149; ++i) {
                body += "[INFO] 普通日志行\n";
            }
            FileUtil::writeFile(path, body);

            std::string got = CrashAnalyzer::analyze(path);
            FileUtil::deleteFile(path);

            if (got != CrashAnalyzer::fallbackMessage()) {
                Logger::instance().error("Launcher",
                    "CrashAnalyzer 验证失败: 命中了 100 行窗口之外的关键词");
                ok = false;
            }
        }

        // ---- 关键词在最后一行 → 应命中 ----
        {
            std::string path = logsDir + "\\crashanalyzer-tail.log";
            std::string body;
            for (int i = 0; i < 149; ++i) {
                body += "[INFO] 普通日志行\n";
            }
            body += "java.lang.OutOfMemoryError\n";
            FileUtil::writeFile(path, body);

            std::string got = CrashAnalyzer::analyze(path);
            FileUtil::deleteFile(path);

            if (got.find("内存不足") == std::string::npos) {
                Logger::instance().error("Launcher",
                    "CrashAnalyzer 验证失败: 末尾关键词未命中");
                ok = false;
            }
        }

        if (ok) {
            Logger::instance().info("Launcher", "CrashAnalyzer 验证通过");
        }
        return ok;
    }

    /**
     * 验证 VersionChecker 的版本比对逻辑
     *
     * 文档依据：04 号文档 11.2 节、08 补充文档 8 部分
     *
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 会真实操作 %TEMP%\NewFogL\.version
     *   · 测试结束后写回一份"一致"的版本，避免污染环境
     */
    bool verifyVersionChecker() {
        using namespace NewFogL;

        bool ok = true;

        std::string path = VersionChecker::getVersionFilePath();
        if (path.empty()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: 无法取得 .version 路径");
            return false;
        }

        // ---- 1. 清理旧文件 → 应返回 true ----
        FileUtil::deleteFile(path);
        if (!VersionChecker::needsReExtract()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: 文件不存在时应返回 true");
            ok = false;
        }

        // ---- 2. 写入当前版本 → 应返回 false ----
        if (!VersionChecker::writeVersionFile(
                VERSION, "2026-10-17T00:00:00Z", RESOURCE_VERSION)) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: writeVersionFile 返回 false");
            return false;
        }
        if (VersionChecker::needsReExtract()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: 版本一致时应返回 false");
            ok = false;
        }

        // ---- 3. 写入旧版本 → 应返回 true ----
        VersionChecker::writeVersionFile(
            VERSION, "2026-10-17T00:00:00Z", "0");
        if (!VersionChecker::needsReExtract()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: 版本不一致时应返回 true");
            ok = false;
        }

        // ---- 4. 写入非法 JSON → 应返回 true ----
        FileUtil::writeFile(path, "{ not valid json");
        if (!VersionChecker::needsReExtract()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: JSON 损坏时应返回 true");
            ok = false;
        }

        // ---- 5. 写入缺少字段的 JSON → 应返回 true ----
        FileUtil::writeFile(path, "{\"exeVersion\":\"1.0.0\"}");
        if (!VersionChecker::needsReExtract()) {
            Logger::instance().error("Launcher",
                "VersionChecker 验证失败: 缺少 resourceVersion 时应返回 true");
            ok = false;
        }

        // ---- 6. 恢复一份"一致"的版本，避免污染环境 ----
        VersionChecker::writeVersionFile(
            VERSION, "2026-10-17T00:00:00Z", RESOURCE_VERSION);

        if (ok) {
            Logger::instance().info("Launcher", "VersionChecker 验证通过");
        }
        return ok;
    }

    /**
     * 验证 InstanceConfig 的默认值与读写往返
     *
     * 文档依据：04 号文档 12.1 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyInstanceConfig(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;
        std::string path = logsDir + "\\instance-smoke.json";
        FileUtil::deleteFile(path);

        // ---- 1. 读不存在的文件 → 应返回默认值 ----
        InstanceConfig c1 = InstanceConfigIO::load(path);
        if (c1.gameVersion != "1.20.1"
            || c1.javaVersion != 17
            || c1.maxMemory != "4G"
            || c1.minMemory != "2G"
            || !c1.javaErrorPrompt.showMissingJava) {
            Logger::instance().error("Launcher",
                "InstanceConfig 验证失败: 默认值不正确");
            ok = false;
        }

        // ---- 2. 改字段后保存 ----
        c1.instanceName = "测试实例";
        c1.loader = "forge";
        c1.loaderVersion = "47.4.26";
        c1.jvmArgs.push_back("-XX:+UseG1GC");
        c1.javaErrorPrompt.showMissingJava = false;

        if (!InstanceConfigIO::save(path, c1)) {
            Logger::instance().error("Launcher",
                "InstanceConfig 验证失败: save 返回 false");
            return false;
        }
        if (!FileUtil::exists(path)) {
            Logger::instance().error("Launcher",
                "InstanceConfig 验证失败: save 后文件不存在");
            return false;
        }

        // ---- 3. 读回来对比 ----
        InstanceConfig c2 = InstanceConfigIO::load(path);
        if (c2.instanceName != "测试实例"
            || c2.loader != "forge"
            || c2.loaderVersion != "47.4.26"
            || c2.jvmArgs.size() != 1
            || c2.jvmArgs[0] != "-XX:+UseG1GC"
            || c2.javaErrorPrompt.showMissingJava != false) {
            Logger::instance().error("Launcher",
                "InstanceConfig 验证失败: 读回值与写入值不一致");
            ok = false;
        }

        // ---- 4. 缺字段的 JSON → 默认值补全 ----
        FileUtil::writeFile(path, "{\"instanceName\":\"残缺\"}");
        InstanceConfig c3 = InstanceConfigIO::load(path);
        if (c3.instanceName != "残缺"
            || c3.gameVersion != "1.20.1"
            || c3.javaVersion != 17) {
            Logger::instance().error("Launcher",
                "InstanceConfig 验证失败: 缺字段未补默认值");
            ok = false;
        }

        FileUtil::deleteFile(path);

        if (ok) {
            Logger::instance().info("Launcher", "InstanceConfig 验证通过");
        }
        return ok;
    }

    /**
     * 验证 InstanceManager 的增删改查
     *
     * 文档依据：04 号文档 12.2 节
     *
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 会真实操作 build\Release\ 下的 versions / NewFogL\instances 等目录
     *   · 测试实例名前缀为 __smoke_test__，测完自动清理
     */
    bool verifyInstanceManager() {
        using namespace NewFogL;

        const std::string testName = "__smoke_test__";
        bool ok = true;

        // 先清理残留
        InstanceManager::remove(testName);

        // ---- 1. exists 在未创建时应为 false ----
        if (InstanceManager::exists(testName)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: 未创建的实例存在");
            return false;
        }

        // ---- 2. 创建目录 ----
        if (!InstanceManager::createInstanceDirectories(testName)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: createInstanceDirectories 返回 false");
            return false;
        }
        if (!FileUtil::isDirectory(
                PathResolver::getInstanceDir(testName))) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: 目录未创建");
            ok = false;
        }

        // ---- 3. 保存配置 ----
        InstanceConfig cfg;
        cfg.instanceName = testName;
        cfg.loader = "fabric";
        cfg.loaderVersion = "0.15.11";

        if (!InstanceManager::save(cfg)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: save 返回 false");
            return false;
        }

        if (!InstanceManager::exists(testName)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: save 后 exists 为 false");
            ok = false;
        }

        // ---- 4. 读取配置 ----
        InstanceConfig loaded = InstanceManager::load(testName);
        if (loaded.instanceName != testName
            || loaded.loader != "fabric"
            || loaded.loaderVersion != "0.15.11") {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: load 回配置不正确");
            ok = false;
        }

        // ---- 5. loadAll 能扫描到 ----
        {
            bool found = false;
            std::vector<InstanceConfig> all = InstanceManager::loadAll();
            for (const auto& c : all) {
                if (c.instanceName == testName) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                Logger::instance().error("Launcher",
                    "InstanceManager 验证失败: loadAll 未扫描到测试实例");
                ok = false;
            }
        }

        // ---- 6. 删除实例 ----
        if (!InstanceManager::remove(testName)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: remove 返回 false");
            ok = false;
        }
        if (InstanceManager::exists(testName)) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: remove 后 exists 仍为 true");
            ok = false;
        }
        if (FileUtil::exists(
                PathResolver::getInstanceDir(testName))) {
            Logger::instance().error("Launcher",
                "InstanceManager 验证失败: remove 后 versions 目录残留");
            ok = false;
        }

        if (ok) {
            Logger::instance().info("Launcher", "InstanceManager 验证通过");
        }
        return ok;
    }

    /**
     * 验证 JunctionSync 的目录链接与数据迁移
     *
     * 文档依据：04 号文档 12.3 节
     *
     * @return 全部通过返回 true
     *
     * 注意事项：
     *   · 测试实例名前缀为 __smoke_junc__，测完自动清理
     *   · 验证了空目录建链、重复建链、普通目录迁移
     */
    bool verifyJunctionSync() {
        using namespace NewFogL;

        const std::string testName = "__smoke_junc__";
        bool ok = true;

        // 清理旧环境
        InstanceManager::remove(testName);

        // ---- 1. 准备实例环境 ----
        InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg;
        cfg.instanceName = testName;
        InstanceManager::save(cfg);

        // ---- 2. 首次同步：所有目录应为 Junction ----
        if (!JunctionSync::syncAll(testName)) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: 首次 syncAll 失败");
            InstanceManager::remove(testName);
            return false;
        }

        std::string modsTarget = PathResolver::getInstanceDir(testName) + "\\mods";
        std::string modsSource = PathResolver::getInstanceCacheDir(testName) + "\\mods";
        if (!Junction::isJunctionPointingTo(modsTarget, modsSource)) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: mods 未正确链接");
            ok = false;
        }

        // ---- 3. 重复同步：应安全跳过 ----
        if (!JunctionSync::syncAll(testName)) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: 重复 syncAll 失败");
            ok = false;
        }

        // ---- 4. 模拟旧数据迁移 ----
        // 先删掉现有的 junction，模拟游戏生成了一个真实的 config 目录
        std::string configTarget = PathResolver::getInstanceDir(testName) + "\\config";
        RemoveDirectoryA(configTarget.c_str());
        FileUtil::createDirectories(configTarget);
        FileUtil::writeFile(configTarget + "\\old.txt", "legacy data");

        // 再次同步，应该会触发迁移
        if (!JunctionSync::syncAll(testName)) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: 迁移旧数据失败");
            ok = false;
        }

        // 验证旧文件被迁到了 cache 里
        std::string configSource = PathResolver::getInstanceCacheDir(testName) + "\\config";
        if (!FileUtil::exists(configSource + "\\old.txt")) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: 旧文件未迁移");
            ok = false;
        }
        // 验证 config 现在变成了 Junction
        if (!Junction::isJunctionPointingTo(configTarget, configSource)) {
            Logger::instance().error("Launcher",
                "JunctionSync 验证失败: 迁移后未正确建链");
            ok = false;
        }

        // 清理
        InstanceManager::remove(testName);

        if (ok) {
            Logger::instance().info("Launcher", "JunctionSync 验证通过");
        }
        return ok;
    }

    /**
     * 验证 PackManifest 的默认值与字段组装
     *
     * 文档依据：04 号文档 9.1 节
     *
     * @return 全部通过返回 true
     */
    bool verifyPackManifest() {
        using namespace NewFogL;

        bool ok = true;

        // ---- 1. 默认值检查 ----
        PackManifest m;
        if (m.formatVersion != 1
            || m.javaVersion != 17
            || m.modCount != 0
            || m.includes.saves != false
            || m.includes.skins != false) {
            Logger::instance().error("Launcher",
                "PackManifest 验证失败: 默认值不正确");
            ok = false;
        }

        // ---- 2. 字段组装 ----
        m.packName = "测试包";
        m.packVersion = "1.0.0";
        m.loader = "forge";
        m.includes.saves = true;

        ModEntry e1;
        e1.file = "mods/F001_jei.jar";
        e1.modId = "jei";
        e1.version = "15.2.0";
        m.mods.push_back(e1);
        m.modCount = static_cast<int>(m.mods.size());

        if (m.packName != "测试包"
            || m.modCount != 1
            || m.mods[0].modId != "jei"
            || m.includes.saves != true) {
            Logger::instance().error("Launcher",
                "PackManifest 验证失败: 字段组装不正确");
            ok = false;
        }

        if (ok) {
            Logger::instance().info("Launcher", "PackManifest 验证通过");
        }
        return ok;
    }
        /**
     * 验证 ManifestValidator 的字段拦截
     *
     * 文档依据：04 号文档 9.2 节
     *
     * @return 全部通过返回 true
     */
    bool verifyManifestValidator() {
        using namespace NewFogL;

        bool ok = true;
        std::string err;

        // 准备一个合法的基础包
        PackManifest base;
        base.formatVersion = 1;
        base.gameVersion = "1.20.1";
        base.loader = "forge";
        base.modCount = 0;

        // ---- 1. 合法包应通过 ----
        if (!ManifestValidator::validate(base, err)) {
            Logger::instance().error("Launcher",
                "ManifestValidator 验证失败: 合法包被拦截 (" + err + ")");
            ok = false;
        }

        // ---- 2. formatVersion 错误 ----
        PackManifest m2 = base;
        m2.formatVersion = 2;
        if (ManifestValidator::validate(m2, err)) {
            Logger::instance().error("Launcher",
                "ManifestValidator 验证失败: 版本过新未被拦截");
            ok = false;
        }

        // ---- 3. gameVersion 错误 ----
        PackManifest m3 = base;
        m3.gameVersion = "1.12.2";
        if (ManifestValidator::validate(m3, err)) {
            Logger::instance().error("Launcher",
                "ManifestValidator 验证失败: 游戏版本错误未被拦截");
            ok = false;
        }

        // ---- 4. loader 错误 ----
        PackManifest m4 = base;
        m4.loader = "quilt";
        if (ManifestValidator::validate(m4, err)) {
            Logger::instance().error("Launcher",
                "ManifestValidator 验证失败: 未知加载器未被拦截");
            ok = false;
        }

        // ---- 5. 模组数量不匹配 ----
        PackManifest m5 = base;
        m5.modCount = 5; // mods 列表还是空的
        if (ManifestValidator::validate(m5, err)) {
            Logger::instance().error("Launcher",
                "ManifestValidator 验证失败: 数量不匹配未被拦截");
            ok = false;
        }

        if (ok) {
            Logger::instance().info("Launcher", "ManifestValidator 验证通过");
        }
        return ok;
    }
    /**
     * 验证 PackExporter 的打包流程
     *
     * 文档依据：04 号文档 9.3 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyPackExporter(const std::string& logsDir) {
        using namespace NewFogL;

        const std::string testName = "__smoke_export__";
        std::string nfpPath = logsDir + "\\test_export.nfp";
        bool ok = true;

        // 准备环境
        InstanceManager::remove(testName);
        InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg;
        cfg.instanceName = testName;
        cfg.loader = "fabric";
        InstanceManager::save(cfg);

        // 在 cache 下假装有一个 mods-deployed
        std::string modsDeployed = PathResolver::getInstanceCacheDir(testName) + "\\mods-deployed";
        FileUtil::createDirectories(modsDeployed);
        FileUtil::writeFile(modsDeployed + "\\dummy.jar", "fake jar content");

        // 设置导出选项
        ExportOptions opt;
        opt.packName = "冒烟测试包";
        opt.packVersion = "1.0.0";
        opt.author = "NewFogL";

        // 执行导出
        ExportResult res = PackExporter::exportPack(
            testName, nfpPath, opt, nullptr);

        if (!res.success) {
            Logger::instance().error("Launcher",
                "PackExporter 验证失败: " + res.errorMsg);
            ok = false;
        } else {
            if (!FileUtil::exists(nfpPath) || res.fileSize == 0) {
                Logger::instance().error("Launcher",
                    "PackExporter 验证失败: .nfp 文件未生成或为空");
                ok = false;
            }
        }

        // 清理
        FileUtil::deleteFile(nfpPath);
        InstanceManager::remove(testName);

        if (ok) {
            Logger::instance().info("Launcher", "PackExporter 验证通过");
        }
        return ok;
    }
        /**
     * 验证 PackImporter 的解包与还原流程
     *
     * 文档依据：04 号文档 9.4 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyPackImporter(const std::string& logsDir) {
        using namespace NewFogL;

        const std::string testName = "__smoke_import__";
        std::string nfpPath = logsDir + "\\test_import.nfp";
        bool ok = true;

        // 1. 先导出一个包用作测试源
        InstanceManager::remove(testName);
             InstanceManager::createInstanceDirectories(testName);
        InstanceConfig cfg;
        cfg.instanceName = testName;
        cfg.loader = "fabric";           // ← 加这行
        cfg.loaderVersion = "0.15.11";   // ← 顺手把版本也补上
        InstanceManager::save(cfg);

        ExportOptions eOpt;
        eOpt.packName = "测试导入";
        PackExporter::exportPack(testName, nfpPath, eOpt, nullptr);

        // 清理刚才的测试实例
        InstanceManager::remove(testName);

        if (!FileUtil::exists(nfpPath)) {
            Logger::instance().error("Launcher",
                "PackImporter 验证失败: 无法生成测试 .nfp");
            return false;
        }

        // 2. 执行导入
        ImportOptions iOpt;
        iOpt.sourceNfpPath = nfpPath;
        iOpt.targetInstanceName = testName;

        ImportResult res = PackImporter::importPack(iOpt, nullptr);

        if (!res.success) {
            Logger::instance().error("Launcher",
                "PackImporter 验证失败: " + res.errorMsg);
            ok = false;
        } else {
            // 验证实例确实建好了
            if (!InstanceManager::exists(testName)) {
                Logger::instance().error("Launcher",
                    "PackImporter 验证失败: 导入后实例不存在");
                ok = false;
            }
        }

        // 3. 清理
        FileUtil::deleteFile(nfpPath);
        InstanceManager::remove(testName);

        if (ok) {
            Logger::instance().info("Launcher", "PackImporter 验证通过");
        }
        return ok;
    }
        /**
     * 验证 RulesParser 的解析与字段提取
     *
     * 文档依据：02 号接口文档 5.1 ~ 5.4 节
     *
     * @param logsDir 沙盒目录
     * @return 全部通过返回 true
     */
    bool verifyRulesParser(const std::string& logsDir) {
        using namespace NewFogL;

        bool ok = true;
        std::string path = logsDir + "\\rules-smoke.json";

        // 1. 构造一份合法的 JSON
        std::string validJson = R"({
            "instanceName": "测试实例",
            "gameVersion": "1.20.1",
            "loader": "forge",
            "loaderVersion": "47.4.26",
            "javaVersion": 17,
            "javaPath": "runtime\\jre-17\\bin\\java.exe",
            "scriptPath": "NewFogL\\scripts\\测试实例.bat",
            "sandboxes": [ {}, {} ],
            "loadOrder": [ "F-001", "B-002" ],
            "cycleGroups": []
        })";
        FileUtil::writeFile(path, validJson);

        LoadRules rules;
        if (!RulesParser::load(path, rules)) {
            Logger::instance().error("Launcher",
                "RulesParser 验证失败: 合法 JSON 解析失败");
            ok = false;
        } else {
            if (rules.instanceName != "测试实例"
                || rules.scriptPath != "NewFogL\\scripts\\测试实例.bat"
                || rules.sandboxCount != 2
                || rules.loadOrderCount != 2) {
                Logger::instance().error("Launcher",
                    "RulesParser 验证失败: 字段提取不正确");
                ok = false;
            }
        }

        // 2. 构造缺少 scriptPath 的 JSON
        std::string missingScript = R"({
            "gameVersion": "1.20.1",
            "instanceName": "无脚本"
        })";
        FileUtil::writeFile(path, missingScript);
        if (RulesParser::load(path, rules)) {
            Logger::instance().error("Launcher",
                "RulesParser 验证失败: 缺 scriptPath 未被拦截");
            ok = false;
        }

        // 3. 构造版本错误的 JSON
        std::string wrongVer = R"({
            "gameVersion": "1.12.2",
            "scriptPath": "x.bat"
        })";
        FileUtil::writeFile(path, wrongVer);
        if (RulesParser::load(path, rules)) {
            Logger::instance().error("Launcher",
                "RulesParser 验证失败: 版本错误未被拦截");
            ok = false;
        }

        // 4. 构造损坏的 JSON
        FileUtil::writeFile(path, "{ not valid json ");
        if (RulesParser::load(path, rules)) {
            Logger::instance().error("Launcher",
                "RulesParser 验证失败: 损坏 JSON 未被拦截");
            ok = false;
        }

        FileUtil::deleteFile(path);

        if (ok) {
            Logger::instance().info("Launcher", "RulesParser 验证通过");
        }
        return ok;
    }
}

/**
 * 程序入口
 *
 * 文档依据：04 号文档 13.1 节 阶段0：初始化
 *
 * @return 0 表示成功；1 表示初始化失败
 */
int main() {
    using namespace NewFogL;

    std::string logsDir = PathResolver::getLogsDir();
    std::string logPath = logsDir + "\\launcher.log";

    if (!FileUtil::createDirectories(logsDir)) {
        std::cerr << "[main] 创建日志目录失败: " << logsDir << std::endl;
        return 1;
    }

    Logger::instance().init(logPath, true);

    Logger::instance().info("Launcher", "NewFogL Launcher v1.0.0 启动");
    Logger::instance().info("Launcher",
        std::string("游戏版本: ") + GAME_VERSION);

    std::cout << "exe 目录:      " << PathResolver::getExeDir()       << std::endl;
    std::cout << "logs 目录:     " << logsDir                        << std::endl;
    std::cout << "日志文件:      " << logPath                        << std::endl;
    std::cout << "versions 目录: " << PathResolver::getVersionsDir() << std::endl;
    std::cout << "runtime 目录:  " << PathResolver::getRuntimeDir()  << std::endl;

    if (verifyFileUtil(logsDir)) {
        std::cout << "FileUtil 验证: 通过" << std::endl;
    } else {
        std::cout << "FileUtil 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyHardLink(logsDir)) {
        std::cout << "HardLink 验证: 通过" << std::endl;
    } else {
        std::cout << "HardLink 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyFileLock(logsDir)) {
        std::cout << "FileLock 验证: 通过" << std::endl;
    } else {
        std::cout << "FileLock 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyJunction(logsDir)) {
        std::cout << "Junction 验证: 通过" << std::endl;
    } else {
        std::cout << "Junction 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyConfig(logsDir)) {
        std::cout << "Config 验证: 通过" << std::endl;
    } else {
        std::cout << "Config 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyProcessMonitor()) {
        std::cout << "ProcessMonitor 验证: 通过" << std::endl;
    } else {
        std::cout << "ProcessMonitor 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyProcessLauncher()) {
        std::cout << "ProcessLauncher 验证: 通过" << std::endl;
    } else {
        std::cout << "ProcessLauncher 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyCrashDetector()) {
        std::cout << "CrashDetector 验证: 通过" << std::endl;
    } else {
        std::cout << "CrashDetector 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyProcessScanner()) {
        std::cout << "ProcessScanner 验证: 通过" << std::endl;
    } else {
        std::cout << "ProcessScanner 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyStateParser()) {
        std::cout << "StateParser 验证: 通过" << std::endl;
    } else {
        std::cout << "StateParser 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyLogForwarder()) {
        std::cout << "LogForwarder 验证: 通过" << std::endl;
    } else {
        std::cout << "LogForwarder 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyCrashAnalyzer(logsDir)) {
        std::cout << "CrashAnalyzer 验证: 通过" << std::endl;
    } else {
        std::cout << "CrashAnalyzer 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyVersionChecker()) {
        std::cout << "VersionChecker 验证: 通过" << std::endl;
    } else {
        std::cout << "VersionChecker 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyInstanceConfig(logsDir)) {
        std::cout << "InstanceConfig 验证: 通过" << std::endl;
    } else {
        std::cout << "InstanceConfig 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyInstanceManager()) {
        std::cout << "InstanceManager 验证: 通过" << std::endl;
    } else {
        std::cout << "InstanceManager 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyJunctionSync()) {
        std::cout << "JunctionSync 验证: 通过" << std::endl;
    } else {
        std::cout << "JunctionSync 验证: 失败（详见日志）" << std::endl;
    }

    if (verifyPackManifest()) {
        std::cout << "PackManifest 验证: 通过" << std::endl;
    } else {
        std::cout << "PackManifest 验证: 失败（详见日志）" << std::endl;
    }
        if (verifyManifestValidator()) {
        std::cout << "ManifestValidator 验证: 通过" << std::endl;
    } else {
        std::cout << "ManifestValidator 验证: 失败（详见日志）" << std::endl;
    }
        if (verifyPackExporter(logsDir)) {
        std::cout << "PackExporter 验证: 通过" << std::endl;
    } else {
        std::cout << "PackExporter 验证: 失败（详见日志）" << std::endl;
    }
        if (verifyPackImporter(logsDir)) {
        std::cout << "PackImporter 验证: 通过" << std::endl;
    } else {
        std::cout << "PackImporter 验证: 失败（详见日志）" << std::endl;
    }
        if (verifyRulesParser(logsDir)) {
        std::cout << "RulesParser 验证: 通过" << std::endl;
    } else {
        std::cout << "RulesParser 验证: 失败（详见日志）" << std::endl;
    }

    Logger::instance().close();
    return 0;
}