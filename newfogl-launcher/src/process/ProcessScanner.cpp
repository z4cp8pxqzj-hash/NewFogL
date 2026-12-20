#include "process/ProcessScanner.h"

#include <set>
#include <sstream>
#include <string>

#include "core/Logger.h"
#include "process/ProcessLauncher.h"

/**
 * ProcessScanner.cpp - 系统进程扫描实现
 *
 * 文档依据：04 号文档（启动器开发文档）7.4 节
 *
 * 职责：
 *   · 用 ProcessLauncher 执行 tasklist
 *   · 解析 CSV 输出，提取 PID 列
 *
 * 依赖：
 *   · ProcessScanner.h
 *   · ProcessLauncher
 *   · Logger
 *   · <sstream> / <string>
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        // tasklist 查询命令
        //   /FI  过滤条件：按映像名过滤（tasklist 不支持 OR，两个名字各查一次）
        //   /FO CSV  输出格式：逗号分隔（带双引号）
        //   /NH  不输出表头
        // M09-012 修复：游戏可能以 javaw.exe 启动（无控制台窗口），
        // 只查 java.exe 会漏掉这类进程
        // 文档依据：04 号文档 7.4 节
        constexpr const char* kTasklistCmds[] = {
            "tasklist /FI \"IMAGENAME eq java.exe\" /FO CSV /NH",
            "tasklist /FI \"IMAGENAME eq javaw.exe\" /FO CSV /NH"
        };

        /**
         * 从一段 tasklist CSV 输出里收集 PID（四引号定位法，M09-012：
         * 两个映像名共用同一解析）
         *
         * @param output tasklist 输出
         * @param seen   已收集 PID 集合（跨查询去重）
         * @param result 输出：PID 列表
         */
        void collectPids(const std::string& output,
                         std::set<unsigned long>& seen,
                         std::vector<unsigned long>& result) {
            // 每行形如： "java.exe","12345","Console","1","123,456 K"
            // 无匹配进程时，tasklist 输出一条中文信息消息（不含双引号）
            std::istringstream iss(output);
            std::string line;
            while (std::getline(iss, line)) {
                if (line.find('"') == std::string::npos) {
                    continue;   // 信息消息行，跳过
                }

                // 定位第 3、4 个双引号，中间夹的就是 PID
                size_t q1 = line.find('"');
                size_t q2 = line.find('"', q1 + 1);
                size_t q3 = line.find('"', q2 + 1);
                size_t q4 = line.find('"', q3 + 1);
                if (q4 == std::string::npos) continue;

                std::string pidStr = line.substr(q3 + 1, q4 - q3 - 1);
                try {
                    unsigned long pid = std::stoul(pidStr);
                    if (seen.insert(pid).second) {
                        result.push_back(pid);
                    }
                } catch (...) {
                    // PID 字段不是数字，跳过该行
                    continue;
                }
            }
        }

    }

    std::vector<unsigned long> ProcessScanner::findJavaProcesses() {
        std::vector<unsigned long> result;
        std::set<unsigned long> seen;

        for (const char* cmd : kTasklistCmds) {
            ProcessResult r = ProcessLauncher::executeAndWait(cmd, "", nullptr);
            if (r.exitCode != 0) {
                Logger::instance().error(kLogModule,
                    "tasklist 执行失败: 退出码 "
                    + std::to_string(r.exitCode));
                continue;
            }
            collectPids(r.output, seen, result);
        }

        Logger::instance().debug(kLogModule,
            "扫描到 " + std::to_string(result.size()) + " 个 java/javaw 进程");
        return result;
    }

    bool ProcessScanner::hasJavaProcess() {
        return !findJavaProcesses().empty();
    }

}