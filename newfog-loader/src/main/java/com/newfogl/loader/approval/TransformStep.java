package com.newfogl.loader.approval;

/**
 * TransformStep - 审批单里的一步
 *
 * 文档依据：11 号文档 3.4 节（审批单结构）、3.6 节（运行期按步骤执行）
 *
 * 职责：
 *   · 记录一条修改的来源、类型、目标、优先级、裁决与执行后的预期哈希
 *
 * 不负责：
 *   · 修改本身的实现（Mixin / coremod 由各自阶段提供）
 *   · 冲突检测（由 ConflictDetector 负责，接入 Mixin 时再加）
 *
 * 字段说明：
 *   · step      同一目标类内的执行序号，从 1 开始
 *   · requestId 全局唯一编号，来自 TransformRequest
 *   · target    目标，形如 net/minecraft/.../Entity 或 Entity.m_12345_()
 *   · priority  排序优先级，数值越小越先执行
 *   · verdict   裁决，只有 APPROVED 会被应用
 *   · reason    裁决原因，APPROVED 时为空串
 *   · hashAfter 应用这一步之后的类哈希；暂未做试用时为空串
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class TransformStep {

    /** 同一目标类内的执行序号，从 1 开始 */
    public final int step;
    /** 全局唯一编号 */
    public final String requestId;
    /** 提出请求的模组 */
    public final String modId;
    /** 所属加载器 */
    public final String loader;
    /** 修改类型 */
    public final TransformKind kind;
    /** 目标类或类.成员 */
    public final String target;
    /** 排序优先级 */
    public final int priority;
    /** 裁决 */
    public final TransformVerdict verdict;
    /** 裁决原因 */
    public final String reason;
    /** 应用之后的预期哈希，可为空串（表示不做逐步校验） */
    public final String hashAfter;

    public TransformStep(int step, String requestId, String modId, String loader,
                         TransformKind kind, String target, int priority,
                         TransformVerdict verdict, String reason, String hashAfter) {
        this.step = step;
        this.requestId = requestId == null ? "" : requestId;
        this.modId = modId == null ? "" : modId;
        this.loader = loader == null ? "" : loader;
        this.kind = kind == null ? TransformKind.MIXIN : kind;
        this.target = target == null ? "" : target;
        this.priority = priority;
        this.verdict = verdict == null ? TransformVerdict.UNVERIFIED : verdict;
        this.reason = reason == null ? "" : reason;
        this.hashAfter = hashAfter == null ? "" : hashAfter;
    }

    /**
     * 从一条转换请求生成步骤
     *
     * @param step    序号
     * @param request 请求
     * @return 步骤
     */
    public static TransformStep of(int step, TransformRequest request) {
        String target = request.targetClass;
        if (!request.targetMember.isEmpty()) {
            target = target.isEmpty() ? request.targetMember
                    : target + '.' + request.targetMember;
        }
        return new TransformStep(step, request.requestId, request.modId, request.loader,
                request.kind, target, request.priority, request.verdict,
                request.reason, "");
    }
}
