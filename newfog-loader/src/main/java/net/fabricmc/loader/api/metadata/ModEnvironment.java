package net.fabricmc.loader.api.metadata;

import net.fabricmc.api.EnvType;

/**
 * ModEnvironment - 模组适用环境
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public enum ModEnvironment {
    CLIENT,
    SERVER,
    UNIVERSAL;

    /**
     * 是否适配给定环境
     *
     * @param type 运行环境
     * @return 适配返回 true
     */
    public boolean matches(EnvType type) {
        if (this == UNIVERSAL) {
            return true;
        }
        return (this == CLIENT) == (type == EnvType.CLIENT);
    }
}
