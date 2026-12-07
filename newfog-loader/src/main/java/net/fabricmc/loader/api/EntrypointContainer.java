package net.fabricmc.loader.api;

/**
 * EntrypointContainer - 入口点容器
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 EntrypointContainer 保持同名同签名
 *   · 供 FabricLoader.getEntrypointContainers 返回
 *
 * 不负责：
 *   · 入口实例化（由 ModDiscovery 负责）
 *
 * 说明：
 *   · 沙盒模式下入口由 ModDiscovery 直接反射调用，不依赖本接口；
 *     这里提供类型，避免模组调用 getEntrypointContainers 时缺类
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface EntrypointContainer<T> {

    /**
     * 入口实例
     *
     * @return 已初始化的入口对象
     */
    T getEntrypoint();

    /**
     * 提供入口的模组容器
     *
     * @return 容器
     */
    ModContainer getProvider();
}
