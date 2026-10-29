#pragma once

#include <string>
#include <vector>

/**
 * JavaScanner.h - 本机 Java 的发现与校验
 *
 * 文档依据：04 号文档 13.4 节（Java 运行时校验）
 *
 * 职责：
 *   · 列出候选目录（照抄 PCL 的清单，含其它启动器自带的运行时）
 *   · 在候选目录里按层级深度查找 java.exe
 *   · 对每个 java.exe 真实跑一次 -XshowSettings:properties -version 并判定是否可用
 *
 * 不负责：
 *   · 决定用哪个 Java（由 JavaResolver 负责）
 *   · 模块清单体检（由 JavaModules 负责，JavaResolver 选择时调用）
 *   · 内置 JRE 的释放（由 RuntimeDeployer 负责）
 *
 * 依赖：
 *   · ProcessLauncher / PathResolver / Logger
 *   · QtCore（目录遍历与环境变量）
 *
 * 被依赖：
 *   · java/JavaResolver - 三层兜底的第三层
 *
 * 说明：
 *   · 判定规则参考 PCL：退出码非 0、lib/ext 残留、fatal error、
 *     版本号异常、32 位，均视为不可用
 *   · 只做只读检查，不写任何文件
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

/**
 * 单个本机 Java 的检测结果
 */
struct JavaInfo {
    std::string exePath;       // java.exe 完整路径
    std::string folder;        // java.exe 所在目录（通常是 bin）
    int         major = 0;     // 主版本号（1.8 记作 8）
    bool        is64Bit = false;
    bool        usable = false;
    std::string encoding;      // file.encoding，仅记录
    std::string rejectReason;  // 不可用原因；可用时为空

    /**
     * @return 日志用的一行描述
     */
    std::string describe() const;
};

class JavaScanner {
public:
    /**
     * 候选目录清单
     *
     * 包含第三方启动器/工具自带的运行时、常规 JDK 安装目录、JDK_HOME/JAVA_HOME
     *
     * @return 存在且去重后的目录列表（native 分隔符）
     */
    static std::vector<std::string> candidateFolders();

    /**
     * 校验单个 java.exe
     *
     * @param exePath java.exe 完整路径
     * @return 检测结果；不可用时 usable 为 false 且 rejectReason 有值
     */
    static JavaInfo check(const std::string& exePath);

    /**
     * 扫描全部候选目录并逐个校验
     *
     * @return 校验过的 Java 列表（含不可用的，便于日志排查）
     */
    static std::vector<JavaInfo> scan();
};

}