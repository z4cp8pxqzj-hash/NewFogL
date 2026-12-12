package net.fabricmc.loader.api.metadata;

import java.util.Map;
import java.util.Optional;

/**
 * ContactInformation - 联系信息
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ContactInformation {

    /** 空联系信息 */
    ContactInformation EMPTY = new ContactInformation() {
        @Override
        public Optional<String> get(String key) {
            return Optional.empty();
        }

        @Override
        public Map<String, String> asMap() {
            return Map.of();
        }
    };

    Optional<String> get(String key);

    Map<String, String> asMap();
}
