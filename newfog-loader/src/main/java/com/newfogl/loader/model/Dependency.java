package com.newfogl.loader.model;

/**
 * Dependency - 模组依赖声明
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.2 节
 *
 * 职责：
 *   · 描述一个模组对另一个模组的依赖关系
 *   · 记录依赖的 modid、版本范围、是否硬依赖、作用端
 *
 * 不负责：
 *   · 解析元数据（由 FabricParser / ForgeParser 负责）
 *   · 校验依赖是否存在（由 DependencyChecker 负责）
 *
 * 被依赖：
 *   · ModDescriptor - 每个 mod 持有硬依赖和软依赖列表
 *   · DependencyChecker - 预检时逐条校验
 *   · DependencyGraph - 拓扑排序时用硬依赖构建图
 */
public class Dependency {

    private String modId;
    private String versionRange;
    private boolean mandatory;
    private String side;

    public Dependency() {
    }

    public Dependency(String modId, String versionRange, boolean mandatory, String side) {
        this.modId = modId;
        this.versionRange = versionRange;
        this.mandatory = mandatory;
        this.side = side;
    }

    public String getModId() {
        return modId;
    }

    public void setModId(String modId) {
        this.modId = modId;
    }

    public String getVersionRange() {
        return versionRange;
    }

    public void setVersionRange(String versionRange) {
        this.versionRange = versionRange;
    }

    public boolean isMandatory() {
        return mandatory;
    }

    public void setMandatory(boolean mandatory) {
        this.mandatory = mandatory;
    }

    public String getSide() {
        return side;
    }

    public void setSide(String side) {
        this.side = side;
    }
}