#include "java/JavaResolver.h"

#include <string>
#include <vector>

#include "core/Logger.h"
#include "java/JavaScanner.h"

/**
 * JavaResolver.cpp - 三层 Java 兜底选择实现
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

namespace {

constexpr const char* kLogModule = "Java";

// 允许比最低要求高出的主版本数，避免选到过新的 Java 反而跑不起来
constexpr int kMaxMajorGap = 8;

/**
 * 判断某个主版本是否满足要求
 *
 * @param major    候选主版本
 * @param required 最低主版本
 * @return 满足返回 true
 */
bool accepts(int major, int required) {
    return major >= required && (major - required) <= kMaxMajorGap;
}

} // namespace

std::string JavaPick::describe() const {
    if (exePath.empty()) return "未找到可用的 Java";
    return "Java " + std::to_string(major) + "（" + source + "）" + exePath;
}

JavaPick JavaResolver::pick(const std::string& configured,
                            const std::string& bundledExe,
                            int requiredMajor) {
    // ---------- 第一层：用户配置 ----------
    if (!configured.empty()) {
        const JavaInfo info = JavaScanner::check(configured);
        if (info.usable && accepts(info.major, requiredMajor)) {
            return {info.exePath, info.major, "用户配置"};
        }
        Logger::instance().warn(kLogModule,
            "用户配置的 Java 不可用，继续向下兜底: " + configured
            + "（" + (info.usable
                        ? "主版本 " + std::to_string(info.major)
                          + "，需要 " + std::to_string(requiredMajor)
                        : info.rejectReason) + "）");
    }

    // ---------- 第二层：内置 JRE ----------
    if (!bundledExe.empty()) {
        const JavaInfo info = JavaScanner::check(bundledExe);
        if (info.usable && accepts(info.major, requiredMajor)) {
            return {info.exePath, info.major, "内置"};
        }
        Logger::instance().warn(kLogModule,
            "内置 Java 不可用，继续向下兜底: " + bundledExe
            + "（" + (info.usable
                        ? "主版本 " + std::to_string(info.major)
                          + "，需要 " + std::to_string(requiredMajor)
                        : info.rejectReason) + "）");
    }

    // ---------- 第三层：扫描本机 ----------
    const std::vector<JavaInfo> list = JavaScanner::scan();

    const JavaInfo* best = nullptr;
    int bestGap = kMaxMajorGap + 1;
    for (const JavaInfo& info : list) {
        if (!info.usable) continue;
        if (!accepts(info.major, requiredMajor)) continue;

        const int gap = info.major - requiredMajor;
        if (gap < bestGap) {
            bestGap = gap;
            best = &info;
        }
    }

    if (best != nullptr) {
        Logger::instance().info(kLogModule,
            "使用本机搜索到的 " + best->describe());
        return {best->exePath, best->major, "本机搜索"};
    }

    Logger::instance().error(kLogModule,
        "三层兜底均失败：用户配置、内置 JRE、本机扫描都没有可用的 Java "
        + std::to_string(requiredMajor));
    return JavaPick();
}

JavaPick JavaResolver::resolveNewFogLoaderJava(const std::string& configured,
                                               const std::string& bundledExe) {
    // NewFog 加载器与三大加载器的安装流程共用 Java 21
    return pick(configured, bundledExe, 21);
}

JavaPick JavaResolver::resolveGameJava(const std::string& configured,
                                       const std::string& bundledExe,
                                       int requiredMajor) {
    return pick(configured, bundledExe, requiredMajor);
}

}