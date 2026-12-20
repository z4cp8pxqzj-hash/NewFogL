package com.newfogl.loader.approval;

import java.util.ArrayList;
import java.util.List;

/**
 * ClassApproval - 单个共享类的审批
 *
 * 文档依据：11 号文档 3.4 节（审批单结构）
 *
 * 职责：
 *   · 记录该类在基线里的哈希，以及允许应用到它身上的步骤
 *   · 记录全部通过步骤执行完的预期哈希 finalHash
 *
 * 不负责：
 *   · 读取类字节（由 ApprovalEngine 构建、共享父运行期读取）
 *   · 决定是否放行（由 RuntimeApprovalGate 负责）
 *
 * 为什么只存哈希而不是整份字节：
 *   · 审批单要能被人看懂、能进版本库；字节交给预转换产物
 *   · 运行期比对哈希即可发现"有人偷偷换了原版类"
 *
 * finalHash 口径（M06-003，文档 3.4 / 3.6 节）：
 *   · 没有通过步骤      → 等于 baselineSha1（这类保持原样就是被批准的状态）
 *   · 通过步骤都有 hashAfter → 取最后一条 APPROVED 步骤的 hashAfter
 *   · 有通过步骤但缺 hashAfter → 空串，且由 ApprovalEngine 计数
 *     （试用 TransformTrial 尚未实现，属于阶段缺口，必须留痕不能静默）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ClassApproval {

    /** 类内部名，形如 net/minecraft/client/Main */
    public final String className;
    /** 基线哈希（SHA-1，十六进制小写） */
    public final String baselineSha1;
    /** 允许应用的步骤，按执行顺序 */
    public final List<TransformStep> steps;
    /** 全部通过步骤执行完的预期哈希；空串表示无法确定（M06-003） */
    public final String finalHash;

    public ClassApproval(String className, String baselineSha1,
                         List<TransformStep> steps) {
        this.className = className == null ? "" : className;
        this.baselineSha1 = baselineSha1 == null ? "" : baselineSha1;
        this.steps = steps == null ? List.of() : List.copyOf(steps);
        this.finalHash = deriveFinalHash(this.baselineSha1, this.steps);
    }

    /**
     * 由基线与通过步骤推导 finalHash
     *
     * M06-003：不接收外部传入的值，保证审批单里 finalHash 与步骤同源——
     * 指纹（11 号文档 3.4 节）不覆盖 classes，读回侧若直接信任单内声明值，
     * 被改过的 finalHash 就会被当成预期结果
     *
     * @param baseline 基线哈希
     * @param steps    步骤列表
     * @return 预期哈希
     */
    private static String deriveFinalHash(String baseline, List<TransformStep> steps) {
        String last = baseline;
        for (TransformStep step : steps) {
            if (!step.verdict.isAllowed()) {
                continue;
            }
            if (step.hashAfter.isEmpty()) {
                // 试用没算出这一步的结果，后面再算也没有依据
                return "";
            }
            last = step.hashAfter;
        }
        return last;
    }

    /**
     * 是否缺少通过步骤的执行后哈希（M06-003 的计数依据）
     *
     * @return 有 APPROVED 步骤且 finalHash 为空时返回 true
     */
    public boolean hasUnverifiedStepHash() {
        return !approvedSteps().isEmpty() && finalHash.isEmpty();
    }

    /**
     * 需要应用的步骤（只保留 APPROVED，其余按文档跳过）
     *
     * @return 可应用步骤列表
     */
    public List<TransformStep> approvedSteps() {
        List<TransformStep> allowed = new ArrayList<>();
        for (TransformStep step : steps) {
            if (step.verdict.isAllowed()) {
                allowed.add(step);
            }
        }
        return allowed;
    }
}
