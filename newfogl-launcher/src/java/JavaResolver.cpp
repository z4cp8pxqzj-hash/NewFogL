#include "java/JavaResolver.h"

#include <algorithm>
#include <string>
#include <vector>

#include "core/Logger.h"
#include "java/JavaModules.h"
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

/**
 * 检查候选 Java 的模块是否完整
 *
 * 缺模块的 Java 能跑 -version，却跑不起游戏；
 * 必须在选择阶段就排除，不能等游戏日志里出现 NoClassDefFoundError。
 *
 * @param info   已通过版本/位数检查的 Java
 * @param role   角色描述，用于日志
 * @param reason 输出：失败原因；可为空指针
 * @return 模块完整返回 true；缺模块记录警告并返回 false
 */
bool modulesComplete(const JavaInfo& info,
                     const char* role,
                     std::string* reason = nullptr) {
    const JavaModuleReport report = JavaModules::inspect(info.exePath);
    if (report.complete()) return true;

    const std::string text =
        std::string(role) + "候选缺少必需模块，跳过: " + info.exePath
        + "（" + report.describe() + "）";
    Logger::instance().warn(kLogModule, text);

    // 只保留第一条原因：用户配置的优先级最高，
    // 不能被后面本机扫描里某个无关候选覆盖
    if (reason != nullptr && reason->empty()) *reason = text;
    return false;
}

} // namespace

std::string JavaPick::describe() const {
    if (exePath.empty()) {
        return reason.empty() ? "未找到可用的 Java" : reason;
    }
    return "Java " + std::to_string(major) + "（" + source + "）" + exePath;
}

JavaPick JavaResolver::pick(const std::string& configured,
                            const std::string& bundledExe,
                            int requiredMajor) {
    // 记录最高优先级的具体失败原因，避免弹窗只能显示"未找到可用的 Java"
    std::string failure;

    // ---------- 第一层：用户配置 ----------
    if (!configured.empty()) {
        const JavaInfo info = JavaScanner::check(configured);
        if (info.usable && accepts(info.major, requiredMajor)
                && modulesComplete(info, "用户配置", &failure)) {
            return {info.exePath, info.major, "用户配置"};
        }
        if (!info.usable || !accepts(info.major, requiredMajor)) {
            const std::string text = "用户配置的 Java 不可用: " + configured
                + "（" + (info.usable
                            ? "主版本 " + std::to_string(info.major)
                              + "，需要 " + std::to_string(requiredMajor)
                            : info.rejectReason) + "）";
            Logger::instance().warn(kLogModule,
                text + "，继续向下兜底");
            if (failure.empty()) failure = text;
        }
    }

    // ---------- 第二层：内置 JRE ----------
    if (!bundledExe.empty()) {
        const JavaInfo info = JavaScanner::check(bundledExe);
        if (info.usable && accepts(info.major, requiredMajor)
                && modulesComplete(info, "内置", &failure)) {
            return {info.exePath, info.major, "内置"};
        }
        if (!info.usable || !accepts(info.major, requiredMajor)) {
            const std::string text = "内置 Java 不可用: " + bundledExe
                + "（" + (info.usable
                            ? "主版本 " + std::to_string(info.major)
                              + "，需要 " + std::to_string(requiredMajor)
                            : info.rejectReason) + "）";
            Logger::instance().warn(kLogModule,
                text + "，继续向下兜底");
            if (failure.empty()) failure = text;
        }
    }

    // ---------- 第三层：扫描本机 ----------
    const std::vector<JavaInfo> list = JavaScanner::scan();

    // 先按版本差排序，再逐个做模块体检：
    // 最接近目标版本的候选缺模块时，继续试下一名，而不是直接放弃本机层
    std::vector<const JavaInfo*> candidates;
    for (const JavaInfo& info : list) {
        if (!info.usable) continue;
        if (!accepts(info.major, requiredMajor)) continue;
        candidates.push_back(&info);
    }

    std::sort(candidates.begin(), candidates.end(),
              [requiredMajor](const JavaInfo* a, const JavaInfo* b) {
                  return (a->major - requiredMajor)
                       < (b->major - requiredMajor);
              });

    for (const JavaInfo* info : candidates) {
        if (!modulesComplete(*info, "本机搜索", &failure)) continue;

        Logger::instance().info(kLogModule,
            "使用本机搜索到的 " + info->describe());
        return {info->exePath, info->major, "本机搜索"};
    }

    if (failure.empty()) {
        failure = "三层兜底均失败：用户配置、内置 JRE、本机扫描都没有"
                  "模块完整且版本满足的 Java "
                  + std::to_string(requiredMajor);
    } else {
        failure = "三层兜底均失败，原因：" + failure;
    }

    Logger::instance().error(kLogModule, failure);
    JavaPick pick;
    pick.reason = failure;
    return pick;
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