#include "java/JavaModules.h"

#include <cstddef>
#include <set>

#include <QFileInfo>
#include <QString>

#include "process/ProcessLauncher.h"

/**
 * JavaModules.cpp - Java 运行环境模块体检实现
 *
 * 说明：
 *   · 只跑一次 java --list-modules，按模块名比对，不依赖文件是否齐全
 *   · 输出格式为 java.base@17.0.12，取 @ 前的模块名
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

const std::vector<std::string>& JavaModules::required() {
    // 说明：
    //   · java.compiler   - Mixin 0.8.7 注册注入点要用 javax.annotation.processing
    //   · java.desktop    - 三大加载器安装器要用 AWT
    //   · jdk.crypto.*    - HTTPS 下载与 TLS 握手
    //   · jdk.charsets    - 部分资源包与非 UTF-8 文本
    //   · jdk.localedata  - 中文区域与日期格式
    static const std::vector<std::string> kRequired = {
        "java.base",
        "java.compiler",
        "java.datatransfer",
        "java.desktop",
        "java.instrument",
        "java.logging",
        "java.management",
        "java.naming",
        "java.net.http",
        "java.prefs",
        "java.security.jgss",
        "java.security.sasl",
        "java.sql",
        "java.transaction.xa",
        "java.xml",
        "jdk.charsets",
        "jdk.crypto.ec",
        "jdk.crypto.cryptoki",
        "jdk.crypto.mscapi",
        "jdk.localedata",
        "jdk.management",
        "jdk.naming.dns",
        "jdk.unsupported",
        "jdk.zipfs"
    };
    return kRequired;
}

std::string JavaModules::join(const std::vector<std::string>& names) {
    std::string out;
    for (std::size_t i = 0; i < names.size(); ++i) {
        if (i > 0) out += "、";
        out += names[i];
    }
    return out;
}

std::string JavaModuleReport::describe() const {
    if (!launched) {
        return failure.empty() ? "无法检查 Java 模块" : failure;
    }
    if (missing.empty()) return "模块完整";
    return "缺少模块: " + JavaModules::join(missing);
}

JavaModuleReport JavaModules::inspect(const std::string& javaExe) {
    JavaModuleReport report;

    if (javaExe.empty()) {
        report.failure = "java.exe 路径为空";
        return report;
    }

    const QString exe = QString::fromStdString(javaExe);
    if (!QFileInfo::exists(exe) || QFileInfo(exe).size() <= 0) {
        report.failure = "java.exe 不存在或为空";
        return report;
    }

    const std::string cmd = "\"" + javaExe + "\" --list-modules";
    const ProcessResult result = ProcessLauncher::executeAndWait(cmd, "", nullptr);
    if (result.exitCode != 0) {
        report.failure = "无法执行 --list-modules（退出码 "
                       + std::to_string(result.exitCode) + "）";
        return report;
    }

    std::set<std::string> present;
    std::size_t start = 0;
    while (start < result.output.size()) {
        std::size_t end = result.output.find('\n', start);
        if (end == std::string::npos) end = result.output.size();

        std::string line = result.output.substr(start, end - start);
        while (!line.empty() && (line.back() == '\r' || line.back() == ' ')) {
            line.pop_back();
        }
        while (!line.empty() && (line.front() == ' ' || line.front() == '\t')) {
            line.erase(line.begin());
        }

        if (!line.empty()) {
            const std::size_t at = line.find('@');
            present.insert(at == std::string::npos
                               ? line
                               : line.substr(0, at));
        }

        start = end + 1;
    }

    report.launched = true;
    for (const std::string& module : required()) {
        if (present.find(module) == present.end()) {
            report.missing.push_back(module);
        }
    }
    return report;
}

}  // namespace NewFogL
