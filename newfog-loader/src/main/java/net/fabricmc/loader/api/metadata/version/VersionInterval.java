package net.fabricmc.loader.api.metadata.version;

import net.fabricmc.loader.api.Version;

/**
 * VersionInterval - 版本区间
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface VersionInterval {

    /** 无界区间 */
    VersionInterval INFINITE = new VersionInterval() {
        @Override
        public boolean isSemantic() {
            return false;
        }

        @Override
        public Version getMin() {
            return null;
        }

        @Override
        public boolean isMinInclusive() {
            return true;
        }

        @Override
        public Version getMax() {
            return null;
        }

        @Override
        public boolean isMaxInclusive() {
            return true;
        }
    };

    boolean isSemantic();

    Version getMin();

    boolean isMinInclusive();

    Version getMax();

    boolean isMaxInclusive();
}
