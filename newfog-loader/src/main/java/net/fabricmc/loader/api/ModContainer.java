package net.fabricmc.loader.api;

import net.fabricmc.loader.api.metadata.ModMetadata;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * ModContainer - 模组容器接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.ModContainer 保持同名同签名
 *   · 暴露模组元数据与自己所在的 jar 路径
 *
 * 不负责：
 *   · 模组扫描与实例化（由 ModDiscovery 负责）
 *   · 入口调用（由 ModDiscovery 负责）
 *
 * 为什么要有根路径：
 *   · 渲染类模组会通过 getRootPaths() / findPath() 找自己的资源
 *   · 只给元数据不给路径，模组拿到的就是空路径或 null，
 *     随后在 Path.getFileSystem() 上抛 NullPointerException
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

    /**
     * 模组根路径
     *
     * @return 至少包含沙盒内 jar 的一个路径；未知时返回空列表
     */
    List<Path> getRootPaths();

    /**
     * 在模组根路径下查找文件
     *
     * @param path 相对路径
     * @return 找到时返回绝对路径
     */
    Optional<Path> findPath(String path);
}
