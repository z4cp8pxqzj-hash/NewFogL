
package com.newfogl.loader.model;
/*
 * LoaderTag - 模组加载器标签
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.3 节
 *
 * 职责：
 *   · 标识一个模组属于哪个加载器
 *   · 提供字符串到枚举的转换
 *
 * 不负责：
 *   · 判断 modid 属于哪个加载器（由 LoaderDetector 负责）
 *   · 解析 jar 文件（由 MetadataScanner 负责）
 *
 * 被依赖：
 *   · MetadataScanner - 扫描时返回 LoaderTag
 *   · PreFlightChecker - 预检时判断加载器
 *   · ModDeployer - 部署时决定文件夹
 */
public enum LoaderTag {

    FORGE("Forge 加载器"),
    NEOFORGE("NeoForge 加载器"),
    FABRIC("Fabric 加载器"),
    UNKNOWN("无法判定归属");

    private final String label;

    LoaderTag(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /**
     * 将字符串转换为 LoaderTag
     * 大小写不敏感，无法匹配返回 UNKNOWN
     *
     * @param name 加载器名称（如 "forge" / "neoforge" / "fabric"）
     * @return 对应的 LoaderTag，无法匹配返回 UNKNOWN
     */
    public static LoaderTag fromString(String name) {
        if (name == null) {
            return UNKNOWN;
        }
        switch (name.toLowerCase()) {
            case "forge":
                return FORGE;
            case "neoforge":
                return NEOFORGE;
            case "fabric":
                return FABRIC;
            default:
                return UNKNOWN;
        }
    }
}