package com.newfogl.loader.approval;

/**
 * TransformKind - 修改类型
 *
 * 文档依据：11 号文档 3.3 节（修改类型）
 *
 * 枚举值：
 *   · MIXIN               混入
 *   · COREMOD             核心模组转换器
 *   · ACCESS_TRANSFORMER  访问权限转换
 *   · LOADER_PATCH        加载器自己的补丁
 *   · UNKNOWN             读回时字段损坏 / 不认识（M06-018：拒绝侧兜底，
 *                          不再按 MIXIN 误登记；UNKNOWN 不等于任何已知
 *                          类型，所有按类型放行的判断天然不命中）
 *
 * 说明：
 *   · 枚举值顺序即文档顺序，不随实现进度调整
 *   · 新增类型必须先在文档登记，避免代码先跑偏
 *
 * @author NewFogL
 * @since 1.0.0
 */
public enum TransformKind {

    /** 混入 */
    MIXIN("混入"),

    /** 核心模组转换器 */
    COREMOD("核心模组转换"),

    /** 访问权限转换 */
    ACCESS_TRANSFORMER("访问权限转换"),

    /** 加载器自己的补丁 */
    LOADER_PATCH("加载器补丁"),

    /** 读回时字段损坏 / 不认识（拒绝侧兜底，M06-018） */
    UNKNOWN("未知类型");

    private final String label;

    TransformKind(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
