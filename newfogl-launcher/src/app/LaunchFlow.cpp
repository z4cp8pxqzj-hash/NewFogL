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
#include "core/RuntimeCatalog.h"
#include "core/RuntimeDeployer.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <memory>
#include <thread>
#include <tlhelp32.h>
#include <psapi.h>

#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonParseError>

#include "ui/MemoryGuard.h"
#include "process/ProcessMonitor.h"
#include "process/ProcessKiller.h"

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
         * UTF-8 路径转宽字符
         *
         * @param text UTF-8 文本
         * @return 宽字符文本；失败返回空串
         */
        std::wstring utf8ToWide(const std::string& text) {
            if (text.empty()) return L"";

            const int size = MultiByteToWideChar(
                CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, text.c_str(),
                                static_cast<int>(text.size()),
                                result.data(), size);
            return result;
        }

        /**
         * 写入安全停机哨兵
         *
         * 文档依据：04 号文档 7.3 节（优先优雅退场）
         *
         * @param path 哨兵路径
         * @return 写入成功返回 true
         */
        bool writeStopFile(const std::string& path) {
            // 先写临时文件再原子改名：Java 侧只会看到"完整出现"或"不存在"，
            // 不会读到写了一半的内容
            const std::wstring target = utf8ToWide(path);
            const std::wstring temp = target + L".tmp";

            HANDLE file = CreateFileW(temp.c_str(), GENERIC_WRITE, 0,
                                      nullptr, CREATE_ALWAYS,
                                      FILE_ATTRIBUTE_NORMAL, nullptr);
            if (file == INVALID_HANDLE_VALUE) {
                Logger::instance().error(kLogModule,
                    "停止哨兵写入失败: " + path + " (代码 "
                    + std::to_string(GetLastError()) + ")");
                return false;
            }

            const char text[] = "stop\n";
            DWORD written = 0;
            const BOOL ok = WriteFile(file, text, sizeof(text) - 1, &written, nullptr);
            FlushFileBuffers(file);
            CloseHandle(file);

            if (!ok) {
                DeleteFileW(temp.c_str());
                return false;
            }

            if (!MoveFileExW(temp.c_str(), target.c_str(),
                             MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
                Logger::instance().error(kLogModule,
                    "停止哨兵改名失败: " + path + " (代码 "
                    + std::to_string(GetLastError()) + ")");
                DeleteFileW(temp.c_str());
                return false;
            }
            return true;
        }

        /**
         * 删除上一次残留的哨兵
         *
         * @param path 哨兵路径
         *
         * 说明：只在文件确实存在时删除，避免把"文件不存在"写成错误
         */
        void deleteStopFile(const std::string& path) {
            DeleteFileW(utf8ToWide(path).c_str());
        }

        /**
         * 统计进程树的工作集总量（MB）
         *
         * 文档依据：04 号文档 7.2 节
         *
         * @param rootPid 根进程 PID（加载器）
         * @return 所有子孙进程 WorkingSet 之和（MB）；查询不到返回 0
         *
         * 说明：
         *   · 加载器会再拉起游戏 JVM，只盯根进程会漏掉真正吃内存的那个
         *   · 用 CreateToolhelp32Snapshot 建父子关系，不依赖命令行匹配
         */
        long long processTreeWorkingSetMB(unsigned long rootPid) {
            HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
            if (snapshot == INVALID_HANDLE_VALUE) {
                return 0;
            }

            struct Entry {
                unsigned long pid;
                unsigned long parent;
            };
            std::vector<Entry> entries;

            PROCESSENTRY32W entry = {};
            entry.dwSize = sizeof(entry);
            if (Process32FirstW(snapshot, &entry)) {
                do {
                    entries.push_back({entry.th32ProcessID, entry.th32ParentProcessID});
                } while (Process32NextW(snapshot, &entry));
            }
            CloseHandle(snapshot);

            std::vector<unsigned long> tree;
            tree.push_back(rootPid);
            for (size_t i = 0; i < tree.size(); ++i) {
                for (const Entry& item : entries) {
                    if (item.parent != tree[i]) continue;
                    if (std::find(tree.begin(), tree.end(), item.pid) != tree.end()) continue;
                    tree.push_back(item.pid);
                }
            }

            long long totalKB = 0;
            for (unsigned long pid : tree) {
                HANDLE process = OpenProcess(
                        PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
                if (process == nullptr) continue;

                PROCESS_MEMORY_COUNTERS_EX counters = {};
                counters.cb = sizeof(counters);
                if (GetProcessMemoryInfo(process,
                        reinterpret_cast<PROCESS_MEMORY_COUNTERS*>(&counters),
                        sizeof(counters))) {
                    totalKB += static_cast<long long>(counters.WorkingSetSize / 1024);
                }
                CloseHandle(process);
            }
            return totalKB / 1024;
        }

        /**
         * PROGRESS 行的拆解结果
         */
        struct ProgressCounter {
            std::string stage;    // SCAN / PRETRANSFORM / ...
            std::string counter;  // 45/200
            int current = 0;
            int total = 0;
        };

        /**
         * 拆解形如 SCAN 45/200 的进度参数
         *
         * @param param PROGRESS 行的剩余内容
         * @return 拆解结果；没有计数时 current/total 为 0
         */
        ProgressCounter parseProgressCounter(const std::string& param) {
            ProgressCounter result;
            const size_t space = param.find(' ');
            result.stage = space == std::string::npos
                    ? param : param.substr(0, space);
            result.counter = space == std::string::npos
                    ? "" : param.substr(space + 1);

            const size_t slash = result.counter.find('/');
            if (slash != std::string::npos) {
                result.current = std::atoi(result.counter.substr(0, slash).c_str());
                result.total = std::atoi(result.counter.substr(slash + 1).c_str());
            }
            return result;
        }

        /**
         * 阶段对应的进度区间与玩家文案
         */
        struct ProgressRange {
            int startPct;
            int endPct;
            const char* text;
        };

        /**
         * 按阶段名查进度区间
         *
         * @param rawStage 阶段名，大小写不敏感
         * @param out      输出区间
         * @return 认识的阶段返回 true
         */
        bool progressRange(const std::string& rawStage, ProgressRange& out) {
            std::string stage = rawStage;
            std::transform(stage.begin(), stage.end(), stage.begin(),
                    [](unsigned char c) {
                        return static_cast<char>(std::toupper(c));
                    });

            if (stage.find("SCAN") != std::string::npos) {
                out = {5, 14, "正在盘查你的整合包..."};
                return true;
            }
            if (stage.find("PREFLIGHT") != std::string::npos) {
                out = {15, 30, "正在做启动前红线检查..."};
                return true;
            }
            if (stage.find("RESOLVE") != std::string::npos) {
                out = {31, 38, "正在梳理模组依赖关系..."};
                return true;
            }
            if (stage.find("SANDBOX") != std::string::npos) {
                out = {39, 45, "正在隔离各加载器沙盒..."};
                return true;
            }
            if (stage.find("DEPLOY") != std::string::npos) {
                out = {46, 60, "正在部署模组到各自房间..."};
                return true;
            }
            if (stage.find("PRETRANSFORM") != std::string::npos) {
                out = {61, 72, "正在解决多加载器冲突，请耐心等待"
                                "（首次启动较慢，之后会很快）..."};
                return true;
            }
            if (stage.find("INSTALL") != std::string::npos) {
                out = {73, 85, "正在准备各加载器的运行库..."};
                return true;
            }
            return false;
        }

        /**
         * 把 current/total 映射到进度区间
         *
         * @param current 当前值
         * @param total   总数；小于等于 0 时取区间起点
         * @param startPct 区间起点
         * @param endPct   区间终点
         * @return 0~100 的百分比
         */
        int percentInRange(int current, int total, int startPct, int endPct) {
            if (total <= 0 || current < 0) return startPct;
            const double ratio = std::min(1.0,
                    std::max(0.0, current / static_cast<double>(total)));
            return startPct + static_cast<int>(
                    std::lround((endPct - startPct) * ratio));
        }

        /**
         * 阶段开始/结束时对应的百分比
         *
         * @param state 状态
         * @return 百分比；不参与进度映射时返回 -1
         */
        int statePercent(LoaderState state) {
            switch (state) {
                case LoaderState::SCAN_START:          return 5;
                case LoaderState::SCAN_DONE:           return 14;
                case LoaderState::PREFLIGHT_START:     return 15;
                case LoaderState::PREFLIGHT_DONE:      return 30;
                case LoaderState::RESOLVE_START:       return 31;
                case LoaderState::RESOLVE_DONE:        return 38;
                case LoaderState::SANDBOX_START:       return 39;
                case LoaderState::SANDBOX_DONE:        return 45;
                case LoaderState::DEPLOY_START:        return 46;
                case LoaderState::DEPLOY_DONE:         return 60;
                case LoaderState::PRETRANSFORM_START:  return 61;
                case LoaderState::PRETRANSFORM_DONE:   return 72;
                case LoaderState::INSTALL_START:       return 73;
                case LoaderState::INSTALL_DONE:        return 85;
                case LoaderState::PLAN_READY:          return 92;
                default:                               return -1;
            }
        }

        /**
         * 阶段对应的玩家文案
         *
         * @param state 状态
         * @param param 附加参数（模组数量、安装摘要等）
         * @return 玩家文案；空串表示沿用现有阶段文字
         */
        std::string stateStageText(LoaderState state, const std::string& param) {
            switch (state) {
                case LoaderState::SCAN_START:
                    return "正在盘查你的整合包...";
                case LoaderState::SCAN_DONE:
                    return param.empty() ? "整合包盘查完成"
                                         : "整合包盘查完成（共 " + param + " 个模组）";
                case LoaderState::PREFLIGHT_START:
                    return "正在做启动前红线检查...";
                case LoaderState::PREFLIGHT_DONE:
                    return "红线检查通过，正在梳理依赖...";
                case LoaderState::RESOLVE_START:
                    return "正在梳理模组依赖关系...";
                case LoaderState::RESOLVE_DONE:
                    return "依赖关系梳理完成";
                case LoaderState::SANDBOX_START:
                    return "正在隔离各加载器沙盒...";
                case LoaderState::SANDBOX_DONE:
                    return "沙盒隔离完成";
                case LoaderState::DEPLOY_START:
                    return "正在部署模组到各自房间...";
                case LoaderState::DEPLOY_DONE:
                    return "模组部署完成";
                case LoaderState::PRETRANSFORM_START:
                    return "正在解决多加载器冲突，请耐心等待"
                           "（首次启动较慢，之后会很快）...";
                case LoaderState::PRETRANSFORM_DONE:
                    return "冲突处理完成，正在准备运行库...";
                case LoaderState::INSTALL_START:
                    return "正在准备各加载器的运行库...";
                case LoaderState::INSTALL_DONE:
                    return "运行库准备完成，正在生成启动计划...";
                case LoaderState::PLAN_READY:
                    return "正在拉起游戏窗口...";
                case LoaderState::CACHE_MATCH:
                    return "已发现上次的验证记录，正在极速拉起游戏...";
                case LoaderState::CACHE_MISS:
                    return "模组有变动，正在重新准备（本次会慢一些）...";
                default:
                    return "";
            }
        }

        /**
         * 把加载器进度翻译成玩家文案
         *
         * 文档依据：12 号文档“玩家可见提示必须可行动”
         *
         * @param param 形如 SCAN 45/200
         * @return 玩家文案；空串表示本次不刷屏
         */
        std::string playerProgressText(const std::string& param) {
            const ProgressCounter progress = parseProgressCounter(param);

            // 每 10 条报一次，避免刷屏；首尾必须报
            if (progress.total > 0 && progress.current > 1
                    && progress.current < progress.total
                    && progress.current % 10 != 0) {
                return "";
            }

            if (progress.stage == "SCAN") {
                return "正在盘查你的整合包... (" + progress.counter + ")";
            }
            if (progress.stage == "PRETRANSFORM") {
                return "正在解决多加载器冲突，请耐心等待"
                       "（首次启动较慢，之后会很快）... (" + progress.counter + ")";
            }
            if (progress.stage == "INSTALL") {
                return "正在准备加载器... (" + progress.counter + ")";
            }
            return "正在处理 " + progress.stage + "... (" + progress.counter + ")";
        }

        /**
         * 解析预计剩余秒数
         *
         * @param param 秒数字符串
         * @return 秒数；非法时返回 0
         */
        int parseSeconds(const std::string& param) {
            return std::max(0, std::atoi(param.c_str()));
        }

        /**
         * 把秒数翻译成玩家文案
         *
         * @param seconds 秒数
         * @return 形如 预计剩余时间：约 2 分钟（泡杯咖啡吧！）
         */
        std::string formatEstimate(int seconds) {
            const int safe = std::max(seconds, 1);
            if (safe < 60) {
                return "预计剩余时间：约 " + std::to_string(safe) + " 秒";
            }
            const int minutes = (safe + 59) / 60;
            return "预计剩余时间：约 " + std::to_string(minutes)
                    + " 分钟（泡杯咖啡吧！）";
        }

        /**
         * 启动时间预估
         *
         * 文档依据：12 号文档“不得凭空猜测，必须基于实际文件状态”
         */
        struct LaunchEstimate {
            int seconds = 30;
            bool cached = false;
            int mods = 0;
            int large = 0;
        };

        /**
         * 检查指纹文件是否是合法的 SHA-256 十六进制串
         *
         * 说明：
         *   · 只判断格式，不在这里重算整份指纹
         *   · 内容级一致性由加载器在 DEPLOY 阶段用真实哈希确认
         *
         * @param cacheDir 实例缓存目录
         * @return 文件存在且内容为 64 位十六进制时返回 true
         */
        bool fingerprintWellFormed(const QString& cacheDir) {
            QFile file(cacheDir + "\\newfog-fingerprint.sha256");
            if (!file.open(QIODevice::ReadOnly)) return false;

            const QString text = QString::fromUtf8(file.readAll()).trimmed();
            file.close();
            if (text.size() != 64) return false;

            for (const QChar c : text) {
                const QChar lower = c.toLower();
                const bool hex = (lower >= '0' && lower <= '9')
                        || (lower >= 'a' && lower <= 'f');
                if (!hex) return false;
            }
            return true;
        }

        /**
         * 校验部署清单与当前 mods 目录是否仍然对应
         *
         * 说明：
         *   · 核对数量与每个来源文件是否仍然存在
         *   · 新增、删除或替换 jar 都会让这里立即判定缓存不可信
         *   · 文件内容是否真的变化由加载器算完整哈希确认，不再依赖 mtime
         *
         * @param cacheDir 实例缓存目录
         * @param modCount 当前 mods 目录的 jar 数量
         * @return 清单可信返回 true
         */
        bool deployManifestMatches(const QString& cacheDir, int modCount) {
            QFile file(cacheDir + "\\deploy-manifest.json");
            if (!file.open(QIODevice::ReadOnly)) return false;

            const QByteArray bytes = file.readAll();
            file.close();

            QJsonParseError error{};
            const QJsonDocument doc = QJsonDocument::fromJson(bytes, &error);
            if (error.error != QJsonParseError::NoError || !doc.isObject()) {
                return false;
            }

            const QJsonArray mappings =
                    doc.object().value("mappings").toArray();
            if (mappings.isEmpty() || mappings.size() != modCount) {
                return false;
            }

            for (const QJsonValue& item : mappings) {
                const QString source =
                        item.toObject().value("source").toString();
                if (source.isEmpty() || !QFileInfo::exists(source)) {
                    return false;
                }
            }
            return true;
        }

        /**
         * 根据 jar 数量、体积与缓存指纹估算启动秒数
         *
         * @param modsDir  实例 mods 目录
         * @param cacheDir 实例缓存目录
         * @return 预估结果
         */
        LaunchEstimate estimateLaunch(const std::string& modsDir,
                                      const std::string& cacheDir) {
            LaunchEstimate estimate;
            QDir dir(QString::fromStdString(modsDir));
            for (const QFileInfo& info : dir.entryInfoList(
                    QStringList() << "*.jar", QDir::Files)) {
                estimate.mods++;
                if (info.size() > 20LL * 1024 * 1024) {
                    estimate.large++;
                }
            }

            // 只有指纹格式正确且部署清单仍与当前 mods 对得上，
            // 才敢按"热启动"预估；否则一律按冷启动算
            const QString cacheRoot = QString::fromStdString(cacheDir);
            estimate.cached = fingerprintWellFormed(cacheRoot)
                    && deployManifestMatches(cacheRoot, estimate.mods);
            if (estimate.cached) {
                estimate.seconds = 30 + estimate.mods / 10;
            } else {
                estimate.seconds = 30 + estimate.mods * 2 + estimate.large * 20;
            }
            return estimate;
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
                        std::function<void(const std::string&)> onMultiVersionReport,
                        ProgressCallback onProgress,
                        TimeoutCallback onTimeout,
                        std::shared_ptr<std::atomic<bool>> abortRequest) {

        // 统一的内部状态上报函数，同时写日志和回调给 UI
        auto report = [&](const std::string& msg) {
            Logger::instance().info(kLogModule, msg);
            if (onOutput) onOutput("[Launcher] " + msg);
        };

        // 进度条从确定的小百分比起步，避免长时间停在"不确定"状态
        if (onProgress) onProgress(1, "正在检查实例与环境...");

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

        if (onProgress) onProgress(2, "正在准备各加载器的安装器...");

        // 三家加载器的官方安装器：内嵌优先，缺了才联网补。
        // 真正的安装由加载器侧的 InstallStage 执行，而且只装"房间里有模组"的那几家，
        // 所以这里只要把安装器文件摆好。取不到不中断启动：
        // 加载器侧会再报一次并把那个房间降级掉，其它房间照常起来
        {
            const std::string installerDir =
                InstallerFetcher::installerDir(PathResolver::getMcDir());
            const RuntimeCatalog catalog =
                RuntimeCatalog::load(PathResolver::getMcDir());
            static const char* const kLoaders[] = { "forge", "neoforge", "fabric" };

            for (const char* loader : kLoaders) {
                std::string fetchError;
                if (!InstallerFetcher::ensure(loader, installerDir, catalog, fetchError)) {
                    report(std::string("[警告] ") + loader + " 安装器未就位: "
                           + fetchError);
                }
            }
        }

        if (onProgress) onProgress(4, "正在读取启动配置...");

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

        // 启动时间预估：基于实际 jar 数量、体积、指纹与部署清单
        const LaunchEstimate estimate = estimateLaunch(modsDir, cacheDir);
        const std::string estimateText = estimate.cached
                ? "已发现上次的验证记录，正在极速拉起游戏..."
                : "预计启动时间：约 " + std::to_string((estimate.seconds + 59) / 60)
                  + " 分钟（首次启动较慢，之后会很快）";
        report(estimateText);
        if (onProgress) onProgress(-1, estimateText);

        // 6. 拉起 NewFog 加载器
        report("正在拉起 NewFog 加载器: " + newfogLoaderJar);

        // 安全停机哨兵与内存守护
        // 文档依据：04 号文档 7.2 / 7.3 节、铁律一 / 三 / 五
        const std::string stopFile = versionsDir + "\\.newfogl-stop";
        // 上一次异常退出可能留下哨兵，先清掉，避免这次一启动就被要求退出
        deleteStopFile(stopFile);

        const auto launchStart = std::chrono::steady_clock::now();
        bool timeoutWarned = false;
        // 准备阶段结束（PLAN_READY）后不再按启动超时告警：
        // 加载器进程会一直活到游戏退出，继续计时会把正常游玩误判成死锁
        std::atomic<bool> prepFinished{false};
        auto monitor = std::make_shared<ProcessMonitor>();
        std::atomic<bool> guardianStop{false};
        std::thread guardian;

        // 运行环境缺失只提示一次，避免每行异常都弹窗
        bool envMissingReported = false;
        // 元空间接近上限只提醒一次，避免每 5 秒刷屏
        bool metaspaceWarned = false;
        // 多加载器共存时加载器会强制开启深度预转换，只提示一次
        bool forcePretransformReported = false;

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

                // 多加载器共存：加载器会强制开启深度预转换与 SRG 基座。
                // 用玩家能看懂的话说明，技术细节留在日志文件
                if (!forcePretransformReported
                        && line.find("[NEWFOG_FORCE_PRETRANSFORM]") == 0) {
                    forcePretransformReported = true;
                    report("[提示] 检测到多个加载器的模组，已自动开启深度预转换模式。"
                           "首次启动会比平时慢一些，之后会复用缓存。");
                    return;
                }

                // 6.0.2 元空间采样：游戏进程每 5 秒上报一次，
                // 采样行只进日志文件，接近上限时给玩家一次明确提醒
                if (line.rfind("[NEWFOG_METASPACE]", 0) == 0) {
                    Logger::instance().debug(kLogModule, line);
                    const size_t pctPos = line.find("pct=");
                    const int pct = pctPos == std::string::npos
                            ? -1
                            : std::atoi(line.c_str() + pctPos + 4);
                    if (!metaspaceWarned && pct >= 90) {
                        metaspaceWarned = true;
                        report("[警告] 游戏类空间（Metaspace）已使用 "
                               + std::to_string(pct)
                               + "%，接近上限；继续增长会导致游戏直接退出。"
                               "建议减少模组数量或调高实例内存。");
                    }
                    return;
                }

                // 6.1 解析 [STATE] 行
                // 文档依据：04 号文档 10.2 节
                std::string param;
                LoaderState state = StateParser::parseState(line, param);
                if (state != LoaderState::UNKNOWN) {
                    // 进度与预估只给玩家翻译后的文案，原始行留日志
                    if (state == LoaderState::PROGRESS) {
                        Logger::instance().info(kLogModule, "[STATE] PROGRESS " + param);
                        const std::string text = playerProgressText(param);
                        if (!text.empty() && onOutput) {
                            onOutput("[Launcher] " + text);
                        }
                        // 进度条按阶段区间推进，避免一直停在不确定状态
                        if (onProgress) {
                            const ProgressCounter progress =
                                    parseProgressCounter(param);
                            ProgressRange range{};
                            if (progressRange(progress.stage, range)) {
                                onProgress(percentInRange(
                                        progress.current, progress.total,
                                        range.startPct, range.endPct),
                                        range.text);
                            }
                        }
                        return;
                    }
                    if (state == LoaderState::ESTIMATE) {
                        Logger::instance().info(kLogModule, "[STATE] ESTIMATE " + param);
                        const std::string text =
                                formatEstimate(parseSeconds(param));
                        if (onOutput) onOutput("[Launcher] " + text);
                        if (onProgress) onProgress(-1, text);
                        return;
                    }

                    std::string stateMsg = "[STATE] " + StateParser::toString(state);
                    if (!param.empty()) stateMsg += " -> " + param;
                    if (onOutput) onOutput(stateMsg);

                    // 阶段文字与百分比同步给 UI
                    const int statePct = statePercent(state);
                    const std::string stageText =
                            stateStageText(state, param);
                    if (onProgress && (statePct >= 0 || !stageText.empty())) {
                        onProgress(statePct, stageText);
                    }
                    if (state == LoaderState::CACHE_MATCH) {
                        report("已确认缓存命中，正在极速拉起游戏...");
                    } else if (state == LoaderState::CACHE_MISS) {
                        report("缓存已失效，本次需要重新准备（之后启动会更快）...");
                    }

                    // 6.2 遇到 PLAN_READY 时，读取 rules
                    // 文档依据：02 号接口文档 5.1 ~ 5.4 节
                    if (state == LoaderState::PLAN_READY) {
                        // 准备工作到此结束，后续是游戏自身加载，不再套启动超时
                        prepFinished.store(true);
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
            allocMB, jvmArgs, gameArgs, gameJava.exePath,
            [&](unsigned long pid) {
                // 句柄由 ProcessMonitor 持有：存活判断与终止都走同一个对象，
                // 不按映像名重新扫描，绝不误伤用户其它 java 进程
                monitor->start(pid);
                Logger::instance().debug(kLogModule,
                        "加载器进程已登记: PID " + std::to_string(pid));

                guardian = std::thread([&, pid, stopFile]() {
                    constexpr int kSliceMs = 200;
                    constexpr int kCheckSlices = 25;           // 5 秒巡检一次
                    constexpr int kGraceSlices = 75;           // 15 秒宽限期
                    constexpr long long kMinSystemFreeMB = 400;
                    // 进程工作集只用于"偏高"提醒，不单独触发停机：
                    // WorkingSet 受 GC、元空间、本地库影响，用它做硬判据
                    // 会让同一实例有时能进、有时被误杀，违反确定性
                    const long long processLimitMB =
                            static_cast<long long>(allocMB) + 2048;
                    bool warnedProcessHigh = false;

                    while (!guardianStop.load()) {
                        // 分片睡眠：主流程结束时最多 200ms 就能退出
                        for (int i = 0; i < kCheckSlices; ++i) {
                            if (guardianStop.load()) return;
                            std::this_thread::sleep_for(
                                    std::chrono::milliseconds(kSliceMs));
                        }
                        if (!monitor->isRunning()) return;

                        // 玩家在超时弹窗里选择"强制关闭"：先杀进程树再收尾
                        if (abortRequest && abortRequest->load()) {
                            report("[警告] 已按您的选择强制关闭游戏。");
                            Logger::instance().warn(kLogModule,
                                    "玩家选择强制关闭，按精确 PID 终止: "
                                    + std::to_string(pid));
                            if (!ProcessKiller::killProcessTree(pid)) {
                                monitor->terminate(1);
                            }
                            return;
                        }

                        // 超时兜底：超过预估 2 倍或绝对 10 分钟就明确告警，
                        // 并交给 UI 弹窗让玩家决定继续等待还是强制关闭
                        const long long elapsed =
                                std::chrono::duration_cast<std::chrono::seconds>(
                                        std::chrono::steady_clock::now() - launchStart)
                                        .count();
                        if (!prepFinished.load() && !timeoutWarned
                                && elapsed > std::min<long long>(
                                    static_cast<long long>(estimate.seconds) * 2,
                                    600)) {
                            timeoutWarned = true;
                            report("[警告] 当前启动时间异常过长，可能发生死锁，"
                                   "建议您强制关闭并检查日志。");
                            if (onTimeout) onTimeout();
                        }

                        MemoryStatus memory;
                        const bool systemLow = queryMemoryStatus(memory)
                                && memory.freeMB < kMinSystemFreeMB;
                        const long long treeMB = processTreeWorkingSetMB(pid);
                        const bool processOver = treeMB > processLimitMB;

                        // 进程占用偏高只提醒一次，不触发停机
                        if (processOver && !warnedProcessHigh
                                && allocMB > 0 && monitor->isRunning()) {
                            warnedProcessHigh = true;
                            Logger::instance().warn(kLogModule,
                                    "进程树工作集 " + std::to_string(treeMB)
                                    + " MB，超过提醒阈值 "
                                    + std::to_string(processLimitMB) + " MB");
                            report("[提示] 游戏内存占用偏高（约 "
                                   + std::to_string(treeMB)
                                   + " MB）。如果出现卡顿，建议关闭其他程序，"
                                   + "或在实例设置里调低内存分配。");
                        }

                        // 只有系统可用内存跌破 400 MB 才进入停机流程：
                        // 此时继续运行会拖垮整个系统，属于确定的危险状态
                        if (!systemLow) continue;

                        Logger::instance().warn(kLogModule,
                                "系统可用内存仅 " + std::to_string(memory.freeMB)
                                + " MB，进入安全停机流程");
                        report("[警告] 电脑可用内存不足（剩余 "
                               + std::to_string(memory.freeMB)
                               + " MB），游戏将先尝试自动保存并退出。"
                               + "建议关闭其他程序，或在实例设置里调低内存分配。");

                        if (!writeStopFile(stopFile)) {
                            report("[警告] 无法通知游戏自动退出，"
                                   "将在 15 秒后关闭游戏。");
                        }

                        // 宽限期：先让游戏存档、释放资源
                        bool exited = false;
                        for (int i = 0; i < kGraceSlices; ++i) {
                            if (!monitor->isRunning()) {
                                exited = true;
                                break;
                            }
                            std::this_thread::sleep_for(
                                    std::chrono::milliseconds(kSliceMs));
                        }
                        if (exited) {
                            report("游戏已安全退出。");
                            return;
                        }

                        report("[警告] 游戏在 15 秒内没有响应退出请求，已强制关闭。");
                        Logger::instance().warn(kLogModule,
                                "宽限期结束，按精确 PID 终止: "
                                + std::to_string(pid));
                        // 先按进程树终止（加载器下面还有游戏 JVM）；
                        // taskkill /T /PID 只作用于该 PID 及其子进程
                        if (!ProcessKiller::killProcessTree(pid)) {
                            monitor->terminate(1);
                        }
                        return;
                    }
                });
            });

        // 加载器已退出，通知守护线程收尾
        guardianStop.store(true);
        if (guardian.joinable()) {
            guardian.join();
        }
        // M09-019 修复：本次会话的哨兵此刻已无意义——守卫触发时游戏
        // 已退出，正常路径游戏退出时哨兵本就不该存在；残留哨兵会被
        // 下次启动误读成"刚被要求退出"，这里统一清掉（启动前的清理保留
        // 作为异常退出的兜底）
        deleteStopFile(stopFile);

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