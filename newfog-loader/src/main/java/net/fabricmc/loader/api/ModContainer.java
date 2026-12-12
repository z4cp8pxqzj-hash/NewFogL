package net.fabricmc.loader.api;

import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.ModOrigin;

import java.nio.file.Path;
import java.util.Collection;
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

    /**
     * 模组根路径（官方 0.15+ 名字）
     *
     * @return 第一个根路径；没有根路径时抛错，不返回 null
     */
    default Path getRootPath() {
        List<Path> roots = getRootPaths();
        if (roots.isEmpty()) {
            throw new IllegalStateException(
                    "模组 " + getMetadata().getId() + " 没有根路径");
        }
        return roots.get(0);
    }

    /**
     * 取模组内一个文件，找不到直接抛错
     *
     * @param path 相对路径
     * @return 绝对路径
     */
    default Path getPath(String path) {
        return findPath(path).orElseThrow(() -> new IllegalStateException(
                "模组 " + getMetadata().getId() + " 里没有 " + path));
    }

    /**
     * 模组来源
     *
     * @return 来源信息
     */
    default ModOrigin getOrigin() {
        List<Path> roots = getRootPaths();
        return new ModOrigin() {
            @Override
            public Kind getKind() {
                return Kind.PATH;
            }

            @Override
            public List<Path> getPaths() {
                return roots;
            }

            @Override
            public String getParentModId() {
                return null;
            }

            @Override
            public String getParentSubLocation() {
                return null;
            }
        };
    }

    /**
     * 所属父模组（内嵌 jar）
     *
     * @return 非内嵌返回空
     */
    default Optional<ModContainer> getContainingMod() {
        return Optional.empty();
    }

    /**
     * 包含的内嵌模组
     *
     * @return 没有返回空集合
     */
    default Collection<ModContainer> getContainedMods() {
        return List.of();
    }
}
