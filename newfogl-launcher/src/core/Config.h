#pragma once

#include <string>
#include <vector>
#include <functional>

/**
 * Config.h - 全局配置读写
 *
 * 文档依据：04 号文档（启动器开发文档）5.3 节
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    struct JavaConfig {
        // 内置 jre-17 路径；空表示 <exe>\runtime\jre-17\bin\java.exe
        std::string jre17Path;
        // 内置 jre-21 路径；空表示 <exe>\runtime\jre-21\bin\java.exe
        std::string jre21Path;
        // 用户指定的完整 JDK（javaw/java 所在 exe）；非空时游戏本体优先用它
        std::string gameJavaPath;
        int         defaultVersion = 17;
    };

    struct UiConfig {
        std::string language     = "zh-CN";
        std::string theme        = "dark";
        int         windowWidth  = 900;
        int         windowHeight = 600;
    };

    struct DownloadConfig {
        std::string mirror     = "official";
        // M09-015：默认 4，对齐 docs/01 附录 D / docs/08 / docs/04
        int         maxThreads = 4;
    };

    struct LoggingConfig {
        bool                     debugEnabled  = true;
        std::vector<std::string> consoleFilter;
    };

    struct Account {
        std::string id;
        std::string type;
        std::string username;
        std::string uuid;
        std::string accessToken;
        std::string refreshToken;
        std::string expiresAt;
        bool        isDefault = false;
        // 皮肤纹理地址，用于生成头像；为空表示该账号没有返回皮肤
        std::string skinUrl;
    };

    /**
     * 离线身份
     *
     * 未登录时启动现有实例使用；uuid 首次生成后写回配置并固定，
     * 避免每次启动 UUID 变化导致存档把玩家认成另一个人
     */
    struct OfflineConfig {
        std::string username = "newfogl";
        std::string uuid;
    };

    /**
     * 全局启动选项
     *
     * 字段存的是下拉框选项原文，读取时按文本回填，避免再做一层枚举映射
     */
    struct LaunchConfig {
        std::string launcherVisibility = "始终显示启动器";
        std::string processPriority    = "高（优先保证游戏运行，游戏性能更佳，但可能造成其他程序卡顿）";
        std::string windowSize         = "全屏";
    };

    /**
     * 全局内存分配
     *
     * autoMode 为 true 时 allocMB 仅作参考值；为 false 时 allocMB 生效
     */
    struct MemoryConfig {
        bool autoMode             = true;
        int  allocMB              = 4096;
        bool optimizeBeforeLaunch = false;
    };

    /**
     * 全局高级选项
     */
    struct AdvancedConfig {
        std::string gcMode        = "尽量使用分代 ZGC";
        bool disableLaunchWrapper = true;
        bool disableUnsafeAgent   = true;
        bool highPerformanceGpu   = true;
        bool experimentalFeatures = false;   // 兼容旧配置保留
    };

    /**
     * 全局背景图片
     */
    struct BackgroundConfig {
        std::string fitMode      = "自动";
        int         opacity      = 100;
        int         blur         = 0;
        bool        colorOverlay = false;
        // 当前使用的背景图文件名（相对 NewFogL\background 目录）
        std::string imageName;
    };

    /**
     * 全局辅助功能
     */
    struct AccessibilityConfig {
        bool autoChinese = true;
    };

    /**
     * 自带运行环境维护
     *
     * autoRepairOnStartup 为 true 时，每次启动先校验内置 JRE 与加载器 jar，
     * 缺失或校验失败就自动补全；为 false 时只记录日志，不自动改写磁盘
     */
    struct RuntimeConfig {
        bool autoRepairOnStartup = true;
    };

    struct GlobalConfig {
        std::string              version = "1.0.0";
        // 兼容旧配置保留
        bool                     firstRunTipShown = false;
        std::vector<Account>     accounts;
        OfflineConfig            offline;
        JavaConfig               java;
        RuntimeConfig            runtime;
        UiConfig                 ui;
        DownloadConfig           download;
        LoggingConfig            logging;
        LaunchConfig             launch;
        MemoryConfig             memory;
        AdvancedConfig           advanced;
        BackgroundConfig         background;
        AccessibilityConfig      accessibility;
    };

    class Config {
    public:
        static GlobalConfig loadGlobal(const std::string& path);
        static void saveGlobal(const std::string& path,
                               const GlobalConfig& config);

        /**
         * 在同一把锁内完成读取、修改与写回
         *
         * 用于账号保存、退出登录等读改写场景，避免两个线程
         * 各自读到旧值后互相覆盖
         *
         * @param path    配置文件路径
         * @param mutator 修改回调，在锁内执行
         */
        static void updateGlobal(const std::string& path,
                                 const std::function<void(GlobalConfig&)>& mutator);

        /**
         * 判断配置中是否存在可用的正版账号（即已登录）
         *
         * 规则：accounts 中存在 type == "microsoft" 且 username 非空的账号。
         * 这里只判断"登录态是否存在"，令牌是否过期由账号模块负责。
         *
         * @param config 已加载的全局配置
         * @return 已登录返回 true，否则 false
         */
        static bool hasLoggedInAccount(const GlobalConfig& config);
    };

}