#pragma once

#include <string>

/**
 * JavaResolver.h - 三层 Java 兜底选择
 *
 * 文档依据：04 号文档 13.4 节
 *
 * 职责：
 *   · 按"用户配置 → 内置 JRE → 本机扫描"的顺序选出可用 Java
 *   · 约束主版本：不满足最低要求的直接跳过，避免
 *     UnsupportedClassVersionError 这类晚期报错
 *
 * 不负责：
 *   · 具体搜索与校验（由 JavaScanner 负责）
 *   · 释放内置 JRE（由 RuntimeDeployer 负责）
 *
 * 被依赖：
 *   · app/LaunchFlow - 启动前解析 java.exe 路径
 *
 * 术语：
 *   · NewFog 加载器 = newfog-loader.jar，固定跑 Java 21
 *   · 三大加载器   = Forge / NeoForge / Fabric，由 NewFog 加载器在安装阶段拉起
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

/**
 * 选择结果
 */
struct JavaPick {
    std::string exePath;   // 选中的 java.exe；为空表示没找到
    int         major = 0; // 主版本号
    std::string source;    // 用户配置 / 内置 / 本机搜索
    std::string reason;    // 失败原因；成功时为空

    /**
     * @return 选中了可用 Java 返回 true
     */
    bool ok() const { return !exePath.empty(); }

    /**
     * @return 日志与弹窗用的一行描述；失败时带上具体原因
     */
    std::string describe() const;
};

class JavaResolver {
public:
    /**
     * 选 NewFog 加载器用的 Java（要求 Java 21）
     *
     * @param configured 用户配置的路径；空表示未配置
     * @param bundledExe 内置 jre-21 的 java.exe 路径
     * @return 选择结果；三层都失败时 exePath 为空
     */
    static JavaPick resolveNewFogLoaderJava(const std::string& configured,
                                            const std::string& bundledExe);

    /**
     * 选游戏本体用的 Java
     *
     * @param configured     用户配置的路径；空表示未配置
     * @param bundledExe     内置 jre-17 的 java.exe 路径
     * @param requiredMajor  最低主版本号（MC 1.20.1 为 17）
     * @return 选择结果；三层都失败时 exePath 为空
     */
    static JavaPick resolveGameJava(const std::string& configured,
                                    const std::string& bundledExe,
                                    int requiredMajor);

private:
    /**
     * 三层兜底的具体实现
     *
     * @param configured    用户配置路径
     * @param bundledExe    内置 java.exe
     * @param requiredMajor 最低主版本
     * @return 选择结果
     */
    static JavaPick pick(const std::string& configured,
                         const std::string& bundledExe,
                         int requiredMajor);
};

}