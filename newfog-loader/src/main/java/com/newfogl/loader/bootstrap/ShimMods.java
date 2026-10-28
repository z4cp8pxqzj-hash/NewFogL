package com.newfogl.loader.bootstrap;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.ModMetadata;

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

        public SimpleContainer(ModMetadata metadata) {
            this.metadata = metadata;
        }

        @Override
        public ModMetadata getMetadata() {
            return metadata;
        }
    }

    /**
     * 用发现结果拼一个容器
     *
     * @param id      模组 id
     * @param version 版本字符串
     * @param name    显示名
     * @return 容器
     */
    public static ModContainer container(String id, String version, String name) {
        return new SimpleContainer(
                new SimpleMetadata(id, new SimpleVersion(version), name));
    }
}
