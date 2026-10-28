package net.fabricmc.api;

/**
 * ModInitializer - Fabric 模组初始化入口接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.api.ModInitializer 同名同签名
 *   · 让沙盒模式下的 Fabric 模组入口类能够被解析并加载
 *
 * 不负责：
 *   · 实例化与调用时机（由 ModDiscovery 反射调用 onInitialize）
 *
 * 说明：
 *   · 本接口只补齐模组入口所需的类型，不是对 fabric-loader 的完整复刻
 *   · 装有真 fabric-loader 时不会走沙盒路径，两者不共存
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModInitializer {

    /**
     * 模组初始化入口
     *
     * 由 ModDiscovery 在沙盒建好后反射调用，只调用一次
     */
    void onInitialize();
}
