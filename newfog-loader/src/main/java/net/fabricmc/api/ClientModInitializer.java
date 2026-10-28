package net.fabricmc.api;

/**
 * ClientModInitializer - Fabric 客户端模组初始化入口接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.api.ClientModInitializer 同名同签名
 *   · 让只声明 client 入口的模组（Sodium 一类）能被加载
 *
 * 不负责：
 *   · 实例化与调用时机（由 ModDiscovery 反射调用 onInitializeClient）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ClientModInitializer {

    /**
     * 客户端模组初始化入口
     *
     * 由 ModDiscovery 在沙盒建好后反射调用，只调用一次
     */
    void onInitializeClient();
}
