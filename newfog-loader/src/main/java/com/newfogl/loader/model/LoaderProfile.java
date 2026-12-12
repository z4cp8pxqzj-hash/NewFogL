package com.newfogl.loader.model;

/**
 * LoaderProfile - 三家加载器的能力档案
 *
 * 文档依据：11 号文档 3.1 / 3.2 节（房间与类加载器职责）、路线甲（一家宿主＋兼容层）
 *
 * 职责：
 *   · 把"每一家需要什么、我们目前具备什么"集中成一张表
 *   · 提供"这个房间能不能在我们的沙盒里跑"的唯一判断入口
 *
 * 不负责：
 *   · 判断房间要求什么（由 RoomRequirements 按规范扫描 jar 得出）
 *   · 映射数据本身（IntermediaryMappings / MojangSrgMappings）
 *   · 拉起进程（LaunchStage / GameProcessLauncher）
 *
 * 为什么要有这张表：
 *   · 之前把"fabric 房间有没有 mixin""用哪张映射表"写死在 LaunchStage 里，
 *     等于按当前实例的观察结果打补丁；换一家加载器、换一批模组就失效
 *   · 现在统一成数据：每家的房间键、映射种类、已具备的能力、官方兜底方式
 *     启动分流与游戏进程都只读这张表，判断逻辑只有一份
 *
 * 能力成熟度跟着阶段推进（B 路线）：
 *   · remapReady：映射是否已实现（intermediary 与 Mojang + SRG 均已实现）
 *   · mixinReady：转换是否已接（B4 之前为 false）
 *   · annotationEntryReady：能否按 @Mod 注解找入口（B5 已实现）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class LoaderProfile {

    /** 房间需要的映射种类 */
    public enum Remap {
        /** 不需要映射：模组直接用运行时名字 */
        NONE,
        /** Fabric 的 intermediary → 混淆名 */
        INTERMEDIARY,
        /** Forge / NeoForge 的 Mojang 官方名 + SRG → 混淆名 */
        MOJANG_SRG
    }

    /** 官方兜底方式：沙盒跑不了时能不能交给官方加载器 */
    public enum Host {
        /** 没有官方兜底，只能走沙盒或跳过 */
        NONE,
        /** 官方 Fabric 加载器（Knot）接管 */
        KNOT
    }

    /** 房间键，同时是 mods-deployed 下的子目录名 */
    public final String roomKey;
    /** 该家需要的映射种类 */
    public final Remap remap;
    /** 该家的映射是否已实现 */
    public final boolean remapReady;
    /** 该家的 Mixin 转换是否已接 */
    public final boolean mixinReady;
    /** 该家能否按注解找入口（@Mod） */
    public final boolean annotationEntryReady;
    /** 官方兜底方式 */
    public final Host host;

    private LoaderProfile(String roomKey, Remap remap, boolean remapReady,
                          boolean mixinReady, boolean annotationEntryReady, Host host) {
        this.roomKey = roomKey;
        this.remap = remap;
        this.remapReady = remapReady;
        this.mixinReady = mixinReady;
        this.annotationEntryReady = annotationEntryReady;
        this.host = host;
    }

    // ---- 档案表：三家 + 兜底房间 ----
    private static final LoaderProfile FORGE = new LoaderProfile(
            "forge", Remap.MOJANG_SRG, true, false, true, Host.NONE);
    private static final LoaderProfile NEOFORGE = new LoaderProfile(
            "neoforge", Remap.MOJANG_SRG, true, false, true, Host.NONE);
    private static final LoaderProfile FABRIC = new LoaderProfile(
            "fabric", Remap.INTERMEDIARY, true, false, false, Host.KNOT);
    private static final LoaderProfile NEWFOG = new LoaderProfile(
            "newfog", Remap.NONE, true, false, false, Host.NONE);

    /**
     * 按房间键取档案
     *
     * @param roomKey forge / neoforge / fabric / newfog
     * @return 档案；不认识的键按 newfog 处理（自带模组，不做转换）
     */
    public static LoaderProfile ofRoom(String roomKey) {
        if (roomKey == null) {
            return NEWFOG;
        }
        switch (roomKey.toLowerCase(java.util.Locale.ROOT)) {
            case "forge":
                return FORGE;
            case "neoforge":
                return NEOFORGE;
            case "fabric":
                return FABRIC;
            default:
                return NEWFOG;
        }
    }

    /**
     * 判断这个房间能不能在我们的沙盒里跑
     *
     * 规则完全由数据决定：房间要求的能力 vs 档案里已具备的能力
     *
     * @param needs 房间提出的要求；null 视为无要求
     * @return 能跑返回 true
     */
    public boolean canRunInSandbox(RoomRequirements needs) {
        return canRunInSandbox(needs, false);
    }

    /**
     * 判断这个房间能不能在我们的沙盒里跑
     *
     * SRG 基座模式下原版类由共享父按 SRG 定义，Fabric 模组已经预转换，
     * Mixin 由 NewFog 自己的引擎绑定共享父统一织入（11 号文档 3.1 节，
     * 共享层一份 Mixin 运行时支持多房间共存），因此该路径下 mixin 能力
     * 视为具备；多房间配置由 GameBootstrap.prepareMixins 统一登记。
     *
     * @param needs   房间提出的要求；null 视为无要求
     * @param srgMode 是否处于 SRG 基座 + 预转换路径
     * @return 能跑返回 true
     */
    public boolean canRunInSandbox(RoomRequirements needs, boolean srgMode) {
        if (needs == null) {
            return true;
        }
        if (needs.mixin && !mixinReady && !srgMode) {
            return false;
        }
        if (needs.coremod && !srgMode) {
            // 非 SRG 基座路径下没有 coremod 字节码补丁实现，直接判不可跑
            return false;
        }
        // SRG 基座 + NewFog 自当宿主时，coremod 不阻断：
        // 由共享层引擎统一尝试织入，未覆盖的 coremod 补丁在运行期告警，
        // 但不把整个房间判死（强推 Forge 支持，11 号文档 2.6 路线甲）
        if (needs.annotationEntry && !annotationEntryReady) {
            return false;
        }
        // 房间里有模组却用不了映射时，模组一碰原版类就缺类，等于白跑
        return remapReady;
    }

    /**
     * 沙盒跑不了时，能否交给官方加载器
     *
     * @return 有官方兜底返回 true
     */
    public boolean hasOfficialHost() {
        return host != Host.NONE;
    }

    /**
     * 档案摘要，供日志使用
     *
     * @return 形如 fabric(intermediary, 映射就绪, 无mixin, 兜底Knot)
     */
    public String summary() {
        return roomKey + "(" + remap.name().toLowerCase(java.util.Locale.ROOT)
                + (remapReady ? ", 映射就绪" : ", 映射未接")
                + (mixinReady ? ", mixin就绪" : ", 无mixin")
                + (annotationEntryReady ? ", 注解入口就绪" : ", 无注解入口")
                + (hasOfficialHost() ? ", 兜底 " + host.name().toLowerCase(java.util.Locale.ROOT) : "")
                + ")";
    }
}
