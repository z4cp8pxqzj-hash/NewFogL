package com.newfogl.loader.approval;

/**
 * TransformVerdict - 单条修改的裁决
 *
 * 文档依据：11 号文档 3.5 节（裁决）
 *
 * 枚举值：
 *   · APPROVED    通过，进入审批单
 *   · REJECTED    拒绝，记录原因
 *   · UNVERIFIED  无法验证，默认拒绝，单独上报
 *   · SKIPPED     依赖被拒，跳过，记录依赖关系
 *
 * 说明：
 *   · 只有 APPROVED 会在运行期允许应用；其余三种一律不应用
 *   · 默认值必须是拒绝侧，避免"忘了填就放行"
 *
 * @author NewFogL
 * @since 1.0.0
 */
public enum TransformVerdict {

    /** 通过 */
    APPROVED,

    /** 拒绝 */
    REJECTED,

    /** 无法验证，默认拒绝 */
    UNVERIFIED,

    /** 依赖被拒，跳过 */
    SKIPPED;

    /**
     * 是否允许应用
     *
     * @return 只有 APPROVED 返回 true
     */
    public boolean isAllowed() {
        return this == APPROVED;
    }
}
