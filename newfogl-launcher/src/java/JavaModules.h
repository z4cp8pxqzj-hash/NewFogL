#pragma once

#include <string>
#include <vector>

/**
 * JavaModules.h - Java 运行环境模块体检
 *
 * 职责：
 *   · 维护运行 Minecraft 1.20.1 与三加载器所需的模块下限清单
 *   · 对任意 java.exe 执行一次 --list-modules，返回缺失模块
 *
 * 不负责：
 *   · 版本号、位数、lib/ext 检查（由 JavaScanner 负责）
 *   · 内置 JRE 的解压与释放（由 RuntimeDeployer 负责）
 *
 * 依赖：
 *   · ProcessLauncher - 执行 java --list-modules
 *   · QtCore - 文件存在性检查
 *
 * 被依赖：
 *   · java/JavaResolver - 选 Java 时拒绝缺模块的候选
 *   · core/RuntimeDeployer - 校验内置 JRE
 *
 * 说明：
 *   · 这是"能不能跑"的下限，不是 jlink 镜像清单的副本；
 *     镜像里通常还有更多模块，这里只校验最容易缺、缺了必炸的 24 个
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

/**
 * 一次模块体检的结果
 */
struct JavaModuleReport {
    bool launched = false;                 // --list-modules 是否成功执行
    std::string failure;                   // 执行失败原因；成功时为空
    std::vector<std::string> missing;      // 缺失的模块名

    /**
     * @return 成功执行且没有缺失模块时返回 true
     */
    bool complete() const { return launched && missing.empty(); }

    /**
     * @return 日志/弹窗用的一行描述
     */
    std::string describe() const;
};

class JavaModules {
public:
    /**
     * 必需模块清单
     *
     * @return 24 个模块名，顺序固定
     */
    static const std::vector<std::string>& required();

    /**
     * 体检一个 java.exe
     *
     * @param javaExe java.exe 完整路径
     * @return 体检结果；进程拉不起来时 launched 为 false
     */
    static JavaModuleReport inspect(const std::string& javaExe);

    /**
     * 把模块名拼成"a、b、c"
     *
     * @param names 模块名列表
     * @return 便于日志阅读的字符串
     */
    static std::string join(const std::vector<std::string>& names);
};

}  // namespace NewFogL
