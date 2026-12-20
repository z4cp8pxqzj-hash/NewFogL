package com.newfogl.loader.version;

/**
 * LoaderVersion - 加载器自身的版本号（单一来源）
 *
 * 文档依据：02 号接口文档 2.1 节（启动器调用加载器）、
 *           AGENTS 11.1（启动大改动必须加版本号）
 *
 * 职责：
 *   · 给日志、版本 json、libraries 坐标提供同一个版本号
 *
 * 不负责：
 *   · 模组版本解析（由 ModVersion 负责）
 *   · 游戏版本或文档版本
 *
 * 升级规则：
 *   · 启动接口、启动管线、外部接入方式的大改动 → 次版本号 +1
 *   · 只修 bug、不改对外行为 → 修订号 +1
 *   · 改完同步 docs/02 的变更记录与 AGENTS.md
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class LoaderVersion {

    /** 加载器名为版本 json 的 launcherVersion 提供取值 */
    public static final String NAME = "NewFogL";

    /**
     * 加载器版本；1.2.0 起支持正版会话参数，1.3.0 起支持 SRG 沙盒与 Mixin 房间，
     * 1.3.1 修启动与房间的 L4 口径，1.3.2 审批单格式升到 v2（finalHash、
     * 依赖传播 SKIPPED、无基线共享类显式放行）
     */
    public static final String VERSION = "1.3.2";

    private LoaderVersion() {
    }
}
