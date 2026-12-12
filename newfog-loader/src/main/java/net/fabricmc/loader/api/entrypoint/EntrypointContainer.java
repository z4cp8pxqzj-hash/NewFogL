package net.fabricmc.loader.api.entrypoint;

import net.fabricmc.loader.api.ModContainer;

/**
 * EntrypointContainer - 入口点容器
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.entrypoint.EntrypointContainer
 *     同名同包同签名（官方包名带 .entrypoint）
 *   · 供 FabricLoader.getEntrypointContainers 返回
 *
 * 不负责：
 *   · 入口实例化（由 ModDiscovery 负责）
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

    /**
     * 入口定义
     *
     * 官方默认实现返回提供者模组的 id。
     *
     * @return 定义字符串
     */
    default String getDefinition() {
        ModContainer provider = getProvider();
        return provider == null ? null : provider.getMetadata().getId();
    }
}
