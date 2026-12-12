package net.fabricmc.loader.api.metadata;

import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.version.VersionInterval;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;

import java.util.Collection;
import java.util.List;

/**
 * ModDependency - 模组依赖声明
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModDependency {

    /** 依赖种类 */
    enum Kind {
        DEPENDS("depends", true, false),
        RECOMMENDS("recommends", true, true),
        SUGGESTS("suggests", true, true),
        CONFLICTS("conflicts", false, false),
        BREAKS("breaks", false, true);

        private final String key;
        private final boolean positive;
        private final boolean soft;

        Kind(String key, boolean positive, boolean soft) {
            this.key = key;
            this.positive = positive;
            this.soft = soft;
        }

        public String getKey() {
            return key;
        }

        public boolean isPositive() {
            return positive;
        }

        public boolean isSoft() {
            return soft;
        }

        public static Kind parse(String key) {
            for (Kind kind : values()) {
                if (kind.key.equals(key)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("未知依赖种类: " + key);
        }
    }

    Kind getKind();

    String getModId();

    boolean matches(Version version);

    Collection<VersionPredicate> getVersionRequirements();

    List<VersionInterval> getVersionIntervals();
}
