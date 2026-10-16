package com.newfogl.loader.model;

/**
 * ModIdentifier - 模组标识
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.4 节
 *
 * 职责：
 *   · 保存模组的全局唯一标识（长 ID 和短编号）
 *   · 关联到对应的 ModDescriptor
 *
 * 不负责：
 *   · 分配 ID（由 MetadataScanner 负责）
 *   · 建立映射表（由 MetadataScanner 负责）
 *
 * 被依赖：
 *   · MetadataScanner - 扫描后为每个 mod 创建
 *   · DependencyGraph - 图节点用 shortId 标识
 */
public class ModIdentifier {

    private String longId;
    private String shortId;
    private ModDescriptor descriptor;

    public ModIdentifier() {
    }

    public ModIdentifier(String longId, String shortId, ModDescriptor descriptor) {
        this.longId = longId;
        this.shortId = shortId;
        this.descriptor = descriptor;
    }

    public String getLongId() {
        return longId;
    }

    public void setLongId(String longId) {
        this.longId = longId;
    }

    public String getShortId() {
        return shortId;
    }

    public void setShortId(String shortId) {
        this.shortId = shortId;
    }

    public ModDescriptor getDescriptor() {
        return descriptor;
    }

    public void setDescriptor(ModDescriptor descriptor) {
        this.descriptor = descriptor;
    }
}