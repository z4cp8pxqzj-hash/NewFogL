package com.newfogl.loader.installer;

/**
 * LoaderKind - 三大外部加载器类型
 *
 * 职责：
 *   · 标识 Forge / NeoForge / Fabric
 *   · 提供字符串到枚举的转换
 *
 * 不负责：
 *   · 安装逻辑（由 LoaderInstallService 负责）
 *   · 模组归属判断（由 LoaderDetector 负责）
 */
public enum LoaderKind {

    FORGE("forge", "Forge"),
    NEOFORGE("neoforge", "NeoForge"),
    FABRIC("fabric", "Fabric");

    private final String key;
    private final String label;

    LoaderKind(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public String getKey() {
        return key;
    }

    public String getLabel() {
        return label;
    }

    /**
     * 解析加载器名
     *
     * @param name 名称，如 forge / neoforge / fabric
     * @return 匹配的枚举；无法识别返回 null
     */
    public static LoaderKind fromString(String name) {
        if (name == null) return null;

        String value = name.trim().toLowerCase();
        for (LoaderKind kind : values()) {
            if (kind.key.equals(value)) return kind;
        }
        return null;
    }
}
