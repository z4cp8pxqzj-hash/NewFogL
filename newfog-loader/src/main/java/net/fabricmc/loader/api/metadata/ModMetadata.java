package net.fabricmc.loader.api.metadata;

import net.fabricmc.loader.api.Version;

/**
 * ModMetadata - 模组元数据接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.metadata.ModMetadata 保持同名
 *   · 暴露模组最基本的四个只读字段
 *
 * 不负责：
 *   · 依赖、提供、自定义字段等其余元数据（沙盒模式不涉及）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModMetadata {

    /**
     * 模组 id
     *
     * @return 例如 "sodium"
     */
    String getId();

    /**
     * 模组版本
     *
     * @return 版本对象
     */
    Version getVersion();

    /**
     * 显示名
     *
     * @return 例如 "Sodium"
     */
    String getName();

    /**
     * 描述
     *
     * @return 描述文本，可能为空串
     */
    String getDescription();

    /**
     * 是否声明了某个自定义字段
     *
     * 文档依据：fabric-loader ModMetadata 契约
     *
     * 说明：沙盒模式不解析自定义字段，固定返回 false；
     * 这是明确的"没有"，不是假装有数据
     *
     * @param key 字段名
     * @return 固定 false
     */
    default boolean containsCustomValue(String key) {
        return false;
    }
}
