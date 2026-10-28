package net.fabricmc.loader.api;

import net.fabricmc.loader.api.metadata.ModMetadata;

/**
 * ModContainer - 模组容器接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.ModContainer 保持同名
 *   · 暴露模组元数据
 *
 * 不负责：
 *   · 模组根路径、来源、文件查找等（沙盒模式不涉及）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModContainer {

    /**
     * 模组元数据
     *
     * @return 元数据对象
     */
    ModMetadata getMetadata();
}
