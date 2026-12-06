package net.fabricmc.loader.api.entrypoint;

/**
 * PreLaunchEntrypoint - Fabric 的 preLaunch 入口接口替身
 *
 * 文档依据：03 号文档 11.2 节（模组入口）、11 号文档 3.11 节（入口按最大兼容性）
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint
 *     同名同签名，供 sodium 这类模组的 preLaunch 入口在沙盒里加载
 *
 * 不负责：
 *   · 调用时机（由 ModDiscovery 在初始化阶段按 preLaunch 组调用）
 *   · 完整 Fabric Loader API 复刻
 *
 * 说明：
 *   · 真实模组探测发现缺少本接口时，入口类在加载阶段就抛
 *     NoClassDefFoundError；补上后 sodium 的 SodiumPreLaunch 才能加载
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface PreLaunchEntrypoint {

    /**
     * 在游戏主类之前执行
     */
    void onPreLaunch();
}
