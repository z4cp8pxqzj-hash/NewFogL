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
 *
 * 不负责：
 *   · 读取类字节（由 ApprovalEngine 构建、共享父运行期读取）
 *   · 决定是否放行（由 RuntimeApprovalGate 负责）
 *
 * 为什么只存哈希而不是整份字节：
 *   · 审批单要能被人看懂、能进版本库；字节交给预转换产物
 *   · 运行期比对哈希即可发现"有人偷偷换了原版类"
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

    public ClassApproval(String className, String baselineSha1,
                         List<TransformStep> steps) {
        this.className = className == null ? "" : className;
        this.baselineSha1 = baselineSha1 == null ? "" : baselineSha1;
        this.steps = steps == null ? List.of() : List.copyOf(steps);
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
