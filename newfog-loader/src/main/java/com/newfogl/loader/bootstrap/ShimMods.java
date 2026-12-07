package com.newfogl.loader.bootstrap;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.ModMetadata;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * ShimMods - 模组容器的只读实现
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 为 fabric-loader API 桩提供 Version / ModMetadata / ModContainer 的实现
 *   · 数据来源是 ModDiscovery 从 jar 清单里读出来的字段
 *
 * 不负责：
 *   · 读取 jar（由 ModDiscovery 负责）
 *   · 保存状态（全部字段只读）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ShimMods {

    private ShimMods() {
    }

    /**
     * 版本号实现
     */
    public static final class SimpleVersion implements Version {

        private final String text;

        public SimpleVersion(String text) {
            this.text = text == null ? "0" : text;
        }

        @Override
        public String getFriendlyString() {
            return text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /**
     * 元数据实现
     */
    public static final class SimpleMetadata implements ModMetadata {

        private final String id;
        private final Version version;
        private final String name;

        public SimpleMetadata(String id, Version version, String name) {
            this.id = id == null ? "" : id;
            this.version = version;
            this.name = name == null ? this.id : name;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public Version getVersion() {
            return version;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return "";
        }
    }

    /**
     * 容器实现
     */
    public static final class SimpleContainer implements ModContainer {

        private final ModMetadata metadata;
        private final List<Path> rootPaths;

        /** jar 根按需挂载的 zip 文件系统；仅 findPath 使用 */
        private volatile FileSystem jarFileSystem;

        public SimpleContainer(ModMetadata metadata, Path rootPath) {
            this.metadata = metadata;
            this.rootPaths = rootPath == null
                    ? List.of()
                    : List.of(rootPath.toAbsolutePath().normalize());
        }

        @Override
        public ModMetadata getMetadata() {
            return metadata;
        }

        @Override
        public List<Path> getRootPaths() {
            return rootPaths;
        }

        @Override
        public Optional<Path> findPath(String path) {
            if (path == null || path.isEmpty()) {
                return Optional.empty();
            }
            for (Path root : rootPaths) {
                Path base = lookupRoot(root);
                if (base == null) {
                    continue;
                }
                Path candidate = base.resolve(path).normalize();
                if (Files.exists(candidate)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        }

        /**
         * 把容器根转换成可 resolve 的查找根
         *
         * 说明：
         *   · 目录根直接使用
         *   · jar 根按需挂载 zip 文件系统，模组才能 findPath 到 jar 内资源
         *   · 挂载后的文件系统跟随进程生命周期，不主动关闭
         *
         * @param root 容器根
         * @return 查找根；无法打开返回 null
         */
        private Path lookupRoot(Path root) {
            if (Files.isDirectory(root)) {
                return root;
            }
            if (!Files.isRegularFile(root)) {
                return null;
            }

            FileSystem fileSystem = jarFileSystem;
            if (fileSystem != null && fileSystem.isOpen()) {
                return fileSystem.getPath("/");
            }

            synchronized (this) {
                if (jarFileSystem != null && jarFileSystem.isOpen()) {
                    return jarFileSystem.getPath("/");
                }
                try {
                    jarFileSystem = FileSystems.newFileSystem(root, Map.of());
                    return jarFileSystem.getPath("/");
                } catch (IOException | RuntimeException e) {
                    return null;
                }
            }
        }
    }

    /**
     * 用发现结果拼一个容器
     *
     * @param id       模组 id
     * @param version  版本字符串
     * @param name     显示名
     * @param rootPath 沙盒内 jar 的绝对路径；内嵌模组传外层 jar
     * @return 容器
     */
    public static ModContainer container(String id, String version, String name,
                                         Path rootPath) {
        return new SimpleContainer(
                new SimpleMetadata(id, new SimpleVersion(version), name), rootPath);
    }
}
