#include "app/LaunchFlow.h"

#include <random>

#include <windows.h>

#include <QDir>
#include <QSettings>
#include <QString>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/Config.h"
#include "auth/TokenCrypto.h"
#include "fs/FileUtil.h"
#include "instance/InstanceManager.h"
#include "instance/InstallerFetcher.h"
#include "instance/JunctionSync.h"
#include "process/ProcessLauncher.h"
#include "ipc/StateParser.h"
#include "ipc/LogForwarder.h"
#include "ipc/RulesParser.h"
#include "guardian/CrashDetector.h"
#include "guardian/CrashAnalyzer.h"
#include "java/JavaResolver.h"
#include "core/RuntimeDeployer.h"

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

        /**
         * 宽字符转 UTF-8
         *
         * @param text 宽字符文本
         * @return UTF-8 文本
         */
        std::string wideToUtf8(const std::wstring& text) {
            if (text.empty()) return "";

            const int size = WideCharToMultiByte(
                CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()),
                nullptr, 0, nullptr, nullptr);
            if (size <= 0) return "";

            std::string result(static_cast<size_t>(size), '\0');
            WideCharToMultiByte(CP_UTF8, 0, text.c_str(),
                                static_cast<int>(text.size()),
                                result.data(), size, nullptr, nullptr);
            return result;
        }

        /**
         * 读取 Windows 系统代理里的 HTTP 地址
         *
         * 只取 host:port；多协议写法（http=...;https=...）优先取 http 段。
         * 读不到或未启用返回空串，由加载器决定是否退回直连。
         *
         * @return 形如 127.0.0.1:7890；没有代理返回空串
         */
        std::string readSystemHttpProxy() {
            HKEY key = nullptr;
            if (RegOpenKeyExW(HKEY_CURRENT_USER,
                              L"Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings",
                              0, KEY_READ, &key) != ERROR_SUCCESS) {
                return "";
            }

            DWORD enabled = 0;
            DWORD size = sizeof(enabled);
            RegQueryValueExW(key, L"ProxyEnable", nullptr, nullptr,
                             reinterpret_cast<LPBYTE>(&enabled), &size);

            std::wstring value;
            if (enabled != 0) {
                wchar_t buffer[512] = {0};
                DWORD bytes = sizeof(buffer);
                DWORD type = 0;
                if (RegQueryValueExW(key, L"ProxyServer", nullptr, &type,
                                     reinterpret_cast<LPBYTE>(buffer), &bytes)
                        == ERROR_SUCCESS && type == REG_SZ) {
                    value.assign(buffer);
                }
            }
            RegCloseKey(key);

            if (value.empty()) {
                return "";
            }

            // 多协议写法：http=host:port;https=host:port;socks=...
            if (value.find(L'=') != std::wstring::npos) {
                std::wstring http;
                size_t pos = 0;
                while (pos <= value.size()) {
                    size_t end = value.find(L';', pos);
                    if (end == std::wstring::npos) end = value.size();
                    const std::wstring part = value.substr(pos, end - pos);
                    if (part.rfind(L"http=", 0) == 0) {
                        http = part.substr(5);
                        break;
                    }
                    pos = end + 1;
                }
                value = http;
            }

            return wideToUtf8(value);
        }

        /**
         * 清理用户填写的启动参数
         *
         * 引号与换行会破坏命令行边界，统一替换为空格
         *
         * @param input 原始参数
         * @return 可安全拼进命令行的参数
         */
        std::string sanitizeArgs(const std::string& input) {
            std::string out;
            out.reserve(input.size());
            for (char c : input) {
                if (c == '"' || c == '\r' || c == '\n' || c == '\0') {
                    out += ' ';
                } else {
                    out += c;
                }
            }
            return out;
        }

        /**
         * 统计实例 mods 目录下的 jar 数量
         *
         * @param modsDir mod 目录
         * @return jar 文件数
         */
        int countModJars(const std::string& modsDir) {
            QDir dir(QString::fromStdString(modsDir));
            if (!dir.exists()) return 0;

            return dir.entryInfoList(QStringList() << "*.jar",
                                     QDir::Files | QDir::NoDotAndDotDot).size();
        }

        /**
         * 计算本次启动的内存分配（MB）
         *
         * 实例设置为：0 跟随全局、1 自动、2 自定义
         *
         * @param instanceName 实例名
         * @param global       全局配置
         * @param modCount     mod 数量
         * @return 分配内存（MB）
         */
        int resolveAllocMB(const std::string& instanceName,
                           const GlobalConfig& global,
                           int modCount) {
            QSettings settings("NewFogL", "Launcher");
            const QString key = "instance/" + QString::fromStdString(instanceName);
            const int allocMode = settings.value(key + "/allocMode", 1).toInt();

            if (allocMode == 2) {
                const int custom = settings.value(key + "/allocMB", 4096).toInt();
                return custom > 0 ? custom : 4096;
            }

            MEMORYSTATUSEX status;
            status.dwLength = sizeof(status);
            const bool hasMemory = GlobalMemoryStatusEx(&status) != 0;

            if (allocMode == 0) {
                if (!global.memory.autoMode) {
                    return global.memory.allocMB > 0 ? global.memory.allocMB : 4096;
                }

                // 全局自动：取可用内存的一半，最多 8 GB，并至少留出安全余量
                if (!hasMemory) return 4096;
                const long long totalMB = status.ullTotalPhys / (1024 * 1024);
                const long long freeMB  = status.ullAvailPhys / (1024 * 1024);
                long long result = (freeMB / 2 / 1024) * 1024;
                if (result < 1024) result = 1024;
                if (result > 8192) result = 8192;

                // 无论怎么算，都不能把可用内存吃光：至少留下 2 GB 或总量的 20%
                long long reserve = totalMB / 5;
                if (reserve < 2048) reserve = 2048;
                if (reserve > 8192) reserve = 8192;
                if (result > freeMB - reserve) result = freeMB - reserve;
                if (result < 1024) result = 1024;
                return static_cast<int>(result);
            }

            // 实例自动：基础 1GB + 每个 Mod 80MB，向上取整到 GB
            long long autoMB = ((1024 + modCount * 80 + 512) / 1024) * 1024;
            if (autoMB < 1024) autoMB = 1024;

            if (hasMemory) {
                const long long totalMB = status.ullTotalPhys / (1024 * 1024);
                const long long freeMB  = status.ullAvailPhys / (1024 * 1024);

                // 机器越大上限越高，但自动值最多 8 GB
                long long maxMB = 3072;
                if (totalMB >= 16384) maxMB = 8192;
                else if (totalMB >= 8192) maxMB = 6144;

                // 安全余量：至少留下 2 GB 或总量的 20%，不能分配全部可用内存
                long long reserve = totalMB / 5;
                if (reserve < 2048) reserve = 2048;
                if (reserve > 8192) reserve = 8192;
                const long long limitMB = freeMB - reserve;
                if (maxMB > limitMB) maxMB = limitMB;
                if (maxMB < 1024) maxMB = 1024;
                if (autoMB > maxMB) autoMB = maxMB;
            }

            return static_cast<int>(autoMB);
        }

        /**
         * 读取实例级 JVM 参数与游戏参数
         *
         * @param instanceName 实例名
         * @param jvmArgs      输出：JVM 参数
         * @param gameArgs     输出：游戏参数
         */
        void resolveArgs(const std::string& instanceName,
                         std::string& jvmArgs,
                         std::string& gameArgs) {
            QSettings settings("NewFogL", "Launcher");
            const QString key = "instance/" + QString::fromStdString(instanceName);

            jvmArgs = sanitizeArgs(
                settings.value(key + "/jvmArgs").toString().toStdString());
            gameArgs = sanitizeArgs(
                settings.value(key + "/gameArgs").toString().toStdString());
        }

        /**
         * 把实例的 options.txt 语言改成简体中文
         *
         * @param instanceDir 实例目录（options.txt 所在的版本目录）
         *
         * 说明：
         *   · 逐行改写，保留用户其它设置，只替换或追加 lang 行
         *   · 文件不存在时新建，只写 lang 一行，游戏首次启动会补齐其余项
         */
        void applyChineseLanguage(const std::string& instanceDir) {
            const std::string path = instanceDir + "\\options.txt";
            const std::string content = FileUtil::readFile(path);

            std::string out;
            bool replaced = false;
            std::size_t start = 0;

            while (start <= content.size()) {
                std::size_t end = content.find('\n', start);
                if (end == std::string::npos) end = content.size();

                std::string line = content.substr(start, end - start);
                if (!line.empty() && line.back() == '\r') line.pop_back();

                if (line.rfind("lang:", 0) == 0) {
                    out += "lang:zh_cn";
                    replaced = true;
                } else {
                    out += line;
                }

                if (end < content.size()) out += '\n';
                if (end == content.size()) break;
                start = end + 1;
            }

            if (!replaced) {
                if (!out.empty() && out.back() != '\n') out += '\n';
                out += "lang:zh_cn\n";
            }

            FileUtil::writeFile(path, out);
        }

        /**
         * 回收启动器自身的工作集
         *
         * 说明：
         *   · 对应全局设置里的"启动游戏前进行内存优化"
         *   · 只影响本进程，不触碰系统里其它程序，失败也不影响启动
         */
        void trimWorkingSet() {
            SetProcessWorkingSetSize(GetCurrentProcess(),
                                     static_cast<SIZE_T>(-1),
                                     static_cast<SIZE_T>(-1));
        }

        /**
         * 找出输出里加载器主动发出的环境缺失标记
         *
         * 文档依据：04 号文档 13.4 / 13.5 节
         *
         * @param text 单行或整段输出
         * @return 第一条以 [NEWFOG_ENV] 开头的行；没有命中时返回空串
         *
         * 说明：
         *   · 只认行首标记，不再扫描 NoClassDefFoundError /
         *     ClassNotFoundException
         *   · 模组探测可选类时会正常打印这两个异常名，按关键词扫描会把
         *     正常启动误判成环境缺失
         *   · 真正的模块缺失由启动前的 JavaModules 体检负责
         */
        std::string findEnvMarkerLine(const std::string& text) {
            static const std::string kMarker = "[NEWFOG_ENV]";

            std::size_t start = 0;
            while (start <= text.size()) {
                std::size_t end = text.find('\n', start);
                if (end == std::string::npos) end = text.size();

                std::string line = text.substr(start, end - start);
                if (!line.empty() && line.back() == '\r') line.pop_back();

                if (line.compare(0, kMarker.size(), kMarker) == 0) {
                    return line;
                }

                if (end == text.size()) break;
                start = end + 1;
            }
            return std::string();
        }

        /**
         * 取出加载器标记行后面的值
         *
         * 文档依据：04 号文档 13.5 节
         *
         * @param text   单行或整段输出
         * @param marker 行首标记，如 "[NEWFOG_MULTIVERSION]"
         * @return 标记后的内容（去首尾空白）；没有命中返回空串
         *
         * 说明：
         *   · 只认行首标记，避免日志正文里的同名字样误触发
         *   · 多版本报告路径可能带空格，所以只去首尾空白，不切分
         */
        std::string findMarkerValue(const std::string& text,
                                    const std::string& marker) {
            std::size_t start = 0;
            while (start <= text.size()) {
                std::size_t end = text.find('\n', start);
                if (end == std::string::npos) end = text.size();

                std::string line = text.substr(start, end - start);
                if (!line.empty() && line.back() == '\r') line.pop_back();

                if (line.compare(0, marker.size(), marker) == 0) {
                    std::string value = line.substr(marker.size());
                    const std::size_t begin = value.find_first_not_of(" \t");
                    if (begin == std::string::npos) {
                        return std::string();
                    }
                    const std::size_t last = value.find_last_not_of(" \t");
                    return value.substr(begin, last - begin + 1);
                }

                if (end == text.size()) break;
                start = end + 1;
            }
            return std::string();
        }

        /**
         * 把全局设置里的 GC 模式翻译成 JVM 参数
         *
         * @param global 全局配置
         * @return 对应的 JVM 参数；选择"自动"时返回空串
         *
         * 说明：
         *   · 全局设置页的"内存管理"下拉框此前只存不生效，这里真正接入启动参数
         */
        std::string resolveGcArg(const GlobalConfig& global) {
            const std::string& mode = global.advanced.gcMode;
            if (mode.find("ZGC") != std::string::npos) return "-XX:+UseZGC";
            if (mode.find("G1") != std::string::npos) return "-XX:+UseG1GC";
            return std::string();
        }

    }

    bool LaunchFlow::loadMultiVersionReport(const std::string& reportPath,
                                            MultiVersionReport& report,
                                            std::string& error) {
        return MultiVersionReport::load(reportPath, report, error);
    }

    int LaunchFlow::run(const std::string& instanceName,
                        std::function<void(const std::string&)> onOutput,
                        std::function<void(const std::string&)> onEnvMissing,
                        std::function<void(const std::string&)> onMultiVersionReport) {

        // 统一的内部状态上报函数，同时写日志和回调给 UI
        auto report = [&](const std::string& msg) {
            Logger::instance().info(kLogModule, msg);
            if (onOutput) onOutput("[Launcher] " + msg);
        };

        // 多版本报告只回调一次，避免流式与整段补扫重复触发
        bool multiVersionReported = false;
        auto notifyMultiVersion = [&](const std::string& path) {
            if (multiVersionReported || path.empty()) return;
            multiVersionReported = true;
            report("检测到重复版本，等待玩家选择保留版本");
            Logger::instance().info(kLogModule,
                "多版本冲突报告: " + path);
            if (onMultiVersionReport) onMultiVersionReport(path);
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
        std::string accessToken;
        std::string userType = "legacy";

        const Account* account = nullptr;
        for (const auto& acc : global.accounts) {
            if (acc.type != "microsoft" || acc.username.empty()) continue;
            if (!account || acc.isDefault) account = &acc;
        }

        if (account) {
            playerName = account->username;
            playerUuid = account->uuid;
            // 令牌在配置里是 DPAPI 密文，必须解密后再交给加载器；
            // 传的是密文或占位值时游戏会按离线会话启动，皮肤不显示
            accessToken = TokenCrypto::unprotect(account->accessToken);
            if (!accessToken.empty()) {
                userType = "msa";
            } else {
                report("[警告] 正版账号缺少可用的访问令牌，本次按离线会话启动，皮肤不会显示");
            }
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
        // 文档依据：04 号文档 13.1 节（Java 选择）
        // 三层兜底：用户配置 → 内置 JRE → 扫描本机已装 Java
        const std::string bundledJre17 =
            PathResolver::getRuntimeDir() + "\\jre-17\\bin\\java.exe";
        const std::string bundledJre21 =
            PathResolver::getRuntimeDir() + "\\jre-21\\bin\\java.exe";

        // 游戏 Java 取值顺序：实例自定义路径 → 实例 Java 主版本 → 全局默认
        // 实例主版本选 21 时，游戏也跑 Java 21；加载器始终是 Java 21
        std::string gameJavaSetting;
        std::string gameBundled;
        int gameJavaRequired = 17;

        if (!cfg.javaPath.empty()) {
            gameJavaSetting = cfg.javaPath;
            gameBundled = bundledJre17;
            report("实例指定游戏 Java: " + cfg.javaPath);
        } else if (cfg.javaVersion == 21) {
            gameJavaSetting = global.java.jre21Path;
            gameBundled = bundledJre21;
            gameJavaRequired = 21;
            report("实例选择游戏 Java 21");
        } else {
            gameJavaSetting = global.java.gameJavaPath.empty()
                ? global.java.jre17Path
                : global.java.gameJavaPath;
            gameBundled = bundledJre17;
        }

        const JavaPick newfogLoaderJava =
            JavaResolver::resolveNewFogLoaderJava(global.java.jre21Path, bundledJre21);
        const JavaPick gameJava =
            JavaResolver::resolveGameJava(gameJavaSetting, gameBundled, gameJavaRequired);

        report("NewFog 加载器 Java: " + newfogLoaderJava.describe());
        report("游戏 Java: " + gameJava.describe());

        // 三层都没找到：直接停在这里，别等加载器抛一堆看不懂的异常
        if (!newfogLoaderJava.ok() || !gameJava.ok()) {
            const std::string javaDetail =
                "NewFog 加载器: " + newfogLoaderJava.describe()
                + "\n游戏: " + gameJava.describe();

            report("[错误] 未找到模块完整的 Java 运行环境"
                   "（NewFog 加载器需要 21，游戏需要实例所选主版本）");
            if (onOutput) onOutput("[Launcher] 检测到运行环境缺失");
            if (onEnvMissing) onEnvMissing(javaDetail);
            return 1;
        }

        std::string newfogLoaderJar =
            PathResolver::getNewFogLDir() + "\\core\\newfog-loader.jar";
        std::string modsDir   = PathResolver::getInstanceModsDir(instanceName);
        std::string cacheDir  = PathResolver::getInstanceCacheDir(instanceName);
        std::string versionsDir = PathResolver::getInstanceDir(instanceName);
        std::string configPath  = PathResolver::getInstanceConfigPath(instanceName);
        std::string logFilePath = PathResolver::getInstanceLogDir(instanceName) + "\\runtime.log";

        // 共存模式下实例不声明加载器：三家 mod 由扫描器按 jar 自己判断归属，
        // 部署进 mods-deployed/{forge,neoforge,fabric,newfog} 四个子目录，
        // 游戏进程里由 GameBootstrap 按子目录划房间。
        // 启动走沙盒路径，官方加载器不参与，所以这里没有“装哪一家”的分支
        {
            std::string modsError;
            // Fabric 房间需要 Fabric API 这类前置，它不在任何官方安装器里，
            // 必须在统计 mod 数量之前补齐
            if (!RuntimeDeployer::ensureBundledMods("fabric", modsDir, modsError)) {
                report("[错误] 释放依赖模组失败: " + modsError);
                return 1;
            }
        }

        // 三家加载器的官方安装器：内嵌优先，缺了才联网补。
        // 真正的安装由加载器侧的 InstallStage 执行，而且只装"房间里有模组"的那几家，
        // 所以这里只要把安装器文件摆好。取不到不中断启动：
        // 加载器侧会再报一次并把那个房间降级掉，其它房间照常起来
        {
            const std::string installerDir =
                InstallerFetcher::installerDir(PathResolver::getMcDir());
            static const char* const kLoaders[] = { "forge", "neoforge", "fabric" };

            for (const char* loader : kLoaders) {
                std::string fetchError;
                if (!InstallerFetcher::ensure(loader, installerDir, fetchError)) {
                    report(std::string("[警告] ") + loader + " 安装器未就位: "
                           + fetchError);
                }
            }
        }

        // 读取界面配置：内存、JVM 参数、游戏参数
        const int modCount = countModJars(modsDir);
        const int allocMB  = resolveAllocMB(instanceName, global, modCount);

        std::string jvmArgs;
        std::string gameArgs;
        resolveArgs(instanceName, jvmArgs, gameArgs);

        // 系统代理：Qt 登录走 Windows 代理，游戏 Java 默认不继承。
        // 把 host:port 传给加载器，由它翻译成显式的 http/https 代理参数，
        // 避免 useSystemProxies 在部分网络下把 HTTP 代理当成 SOCKS
        const std::string systemProxy = readSystemHttpProxy();
        if (!systemProxy.empty()) {
            jvmArgs += " -Dnewfogl.systemProxy=" + systemProxy;
            report("系统代理: " + systemProxy);
        }

        // 全局设置的 GC 模式放在用户参数之前，用户仍可用自己的参数覆盖
        const std::string gcArg = resolveGcArg(global);
        if (!gcArg.empty()) {
            jvmArgs = gcArg + (jvmArgs.empty() ? std::string() : " " + jvmArgs);
            report("GC 模式: " + gcArg);
        }

        report("内存分配: " + std::to_string(allocMB) + " MB（Mod 数量 "
               + std::to_string(modCount) + "）");
        if (!jvmArgs.empty()) {
            report("JVM 参数: " + jvmArgs);
        }
        if (!gameArgs.empty()) {
            report("游戏参数: " + gameArgs);
        }

        // 全局设置：启动前回收自身工作集
        if (global.memory.optimizeBeforeLaunch) {
            trimWorkingSet();
            report("启动前内存优化已完成");
        }

        // 全局设置：游戏语言自动设为简体中文
        if (global.accessibility.autoChinese) {
            applyChineseLanguage(versionsDir);
            report("已确保游戏语言为简体中文");
        }

        // 5. 准备 IPC 工具
        // 文档依据：04 号文档 10.3 节
        LogForwarder logFwd;
        logFwd.setUiCallback([&](const std::string& line) {
            if (onOutput) onOutput("[Log] " + line);
        });

        // 6. 拉起 NewFog 加载器
        report("正在拉起 NewFog 加载器: " + newfogLoaderJar);

        // 运行环境缺失只提示一次，避免每行异常都弹窗
        bool envMissingReported = false;

        ProcessResult result = ProcessLauncher::launchLoader(
            newfogLoaderJava.exePath, newfogLoaderJar, instanceName,
            modsDir, cacheDir, versionsDir, configPath, logFilePath,
            [&](const std::string& line) {
                // 6.0 多版本冲突：只认加载器主动发出的行首标记
                // 文档依据：04 号文档 13.5 节
                if (!multiVersionReported) {
                    const std::string reportPath =
                        findMarkerValue(line, "[NEWFOG_MULTIVERSION]");
                    if (!reportPath.empty()) {
                        notifyMultiVersion(reportPath);
                        // 标记只用于启动器处理，不把原文转发到日志面板
                        return;
                    }
                }

                // 6.0.1 运行环境缺失：只认加载器主动发出的行首标记
                // 文档依据：04 号文档 13.5 节
                if (!envMissingReported) {
                    const std::string markerLine = findEnvMarkerLine(line);
                    if (!markerLine.empty()) {
                        envMissingReported = true;
                        Logger::instance().warn(kLogModule,
                            "检测到运行环境缺失标记: " + markerLine);
                        if (onOutput) {
                            onOutput("[Launcher] 检测到运行环境缺失");
                        }
                        if (onEnvMissing) onEnvMissing(markerLine);
                    }
                }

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
            playerName, playerUuid, accessToken, userType, true /* 禁用多人游戏 */,
            allocMB, jvmArgs, gameArgs, gameJava.exePath);

        // 流式回调可能因管道分块漏掉半行，进程结束后按整段输出再扫一次
        if (!multiVersionReported) {
            const std::string reportPath =
                findMarkerValue(result.output, "[NEWFOG_MULTIVERSION]");
            if (!reportPath.empty()) {
                notifyMultiVersion(reportPath);
            }
        }

        // 运行环境缺失同样按整段输出补扫
        if (!envMissingReported) {
            const std::string markerLine = findEnvMarkerLine(result.output);
            if (!markerLine.empty()) {
                envMissingReported = true;
                Logger::instance().warn(kLogModule,
                    "退出后补扫到运行环境缺失标记: " + markerLine);
                report("检测到运行环境缺失");
                if (onEnvMissing) onEnvMissing(markerLine);
            }
        }

        // 7. 处理加载器退出结果
        // 文档依据：04 号文档 8.1 / 8.2 节
        report("========== NewFog 加载器进程退出，退出码: "
               + std::to_string(result.exitCode) + " ==========");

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