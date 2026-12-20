package com.newfogl.loader.sandbox;

import com.newfogl.loader.approval.ApprovalEngine;
import com.newfogl.loader.approval.ApprovalFingerprint;
import com.newfogl.loader.approval.ApprovalPlan;
import com.newfogl.loader.approval.ClassApproval;

import java.util.ArrayList;
import java.util.List;

/**
 * RuntimeApprovalGate - 运行期审批关卡
 *
 * 文档依据：11 号文档 3.6 节（运行期审批，强制点在共享父定义共享类之前）
 *
 * 职责：
 *   · 在共享父 defineClass 之前，校验这类原版类是否在审批单内、字节是否等于基线
 *   · 返回放行或拒绝，并累计各类计数与样例
 *
 * 不负责：
 *   · 生成审批单（由 ApprovalEngine 负责）
 *   · 应用 Mixin / coremod（接入后在这里按步骤执行，当前步骤集为空）
 *
 * 被依赖：
 *   · NewFogSharedClassLoader - findClass 中调用 check()
 *
 * 判定规则（默认拒绝侧）：
 *   · 审批单无效（指纹为空）         → 全部拒绝
 *   · 类未登记在审批单里             → 拒绝（有人塞了不在基线里的原版类）
 *   · 字节哈希与基线不一致           → 拒绝（原版类被改动且没有审批记录）
 *   · 一致                           → 放行
 *   · 无基线的共享类（M05-005）      → EXEMPT_NO_BASELINE 显式放行并计数
 *
 * 审批门的覆盖范围（M05-005，11 号文档 3.2 / 3.6 节）：
 *   · 审批单只登记"有基线的共享类"——基线 jar 里的原版类，可核对哈希
 *   · 共享父还要定义第三方共享库（asm / slf4j 之类），它们不在基线里，
 *     全部拒绝会让共享父无法工作；但"不在审批单里"不能等于"没看过"，
 *     必须显式判定成 EXEMPT_NO_BASELINE，单独计数、给样例、进汇总，
 *     这样"哪些类绕过了基线核对"是一个可核对的数字
 *
 * 为什么先"拒绝"而不是"放行并记录"：
 *   · 用户要求"修改原版类的时候交给我们判断"
 *   · 放行再记录等于先污染再解释，类一旦定义无法撤销
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RuntimeApprovalGate {

    /** 单次判定结果 */
    public enum Decision {
        /** 放行 */
        ALLOW,
        /** 类未登记 */
        NOT_REGISTERED,
        /** 哈希与基线不一致 */
        HASH_MISMATCH,
        /** 审批单无效 */
        PLAN_INVALID,
        /** 无基线的共享类：显式判定放行并计数（M05-005） */
        EXEMPT_NO_BASELINE
    }

    private final ApprovalPlan plan;

    /**
     * 单据自洽判定（M06-019）：构造时按 11 号文档 3.4 节算法用读回的
     * 字段重算一次指纹并与单内值比对。false 时全部类按 PLAN_INVALID 拒绝——
     * 换模组 / 改版本 / 篡改单内任何字段（含 planVersion 自身）都会命中
     */
    private final boolean fingerprintValid;

    private int allowed;
    private int rejected;
    /** 无基线共享类的放行数（M05-005） */
    private int exemptNoBaseline;
    private final List<String> rejectSamples = new ArrayList<>();
    /** 无基线共享类样例（M05-005，最多 20 条） */
    private final List<String> exemptSamples = new ArrayList<>();

    /**
     * @param plan 审批单；为 null 表示不启用审批（旧路径）
     */
    public RuntimeApprovalGate(ApprovalPlan plan) {
        this.plan = plan;
        this.fingerprintValid = plan != null
                && !plan.fingerprint.isEmpty()
                && ApprovalFingerprint.compute(
                        plan.gameVersion, plan.loaderVersions,
                        plan.mods(), plan.planVersion).equalsIgnoreCase(plan.fingerprint);
    }

    /**
     * 判定一个类能否定义（按有基线的共享类处理）
     *
     * @param className 类内部名，形如 net/minecraft/client/Main
     * @param bytes     即将定义的字节
     * @return 判定结果
     */
    public Decision check(String className, byte[] bytes) {
        return check(className, bytes, true);
    }

    /**
     * 判定一个类能否定义
     *
     * M05-005：requireBaseline=false 表示这类由共享父定义但没有基线可核对
     * （第三方共享库）。判定仍然走同一道门，只是未登记时不拒绝而是显式放行计数。
     *
     * @param className        类内部名，形如 net/minecraft/client/Main
     * @param bytes            即将定义的字节
     * @param requireBaseline  是否要求这类在审批单里登记（原版类为 true）
     * @return 判定结果
     */
    public Decision check(String className, byte[] bytes, boolean requireBaseline) {
        // 调用方传的是 JVM 二进制名（net.minecraft.client.Main），
        // 审批单按内部名（net/minecraft/client/Main）建键，这里统一
        String internalName = className.replace('.', '/');

        if (!fingerprintValid) {
            reject(internalName, plan == null || plan.fingerprint.isEmpty()
                    ? "审批单无效" : "指纹不匹配（模组集合或审批单已变化）");
            return Decision.PLAN_INVALID;
        }

        ClassApproval approval = plan.get(internalName);
        if (approval == null) {
            if (requireBaseline) {
                reject(internalName, "未在审批单登记");
                return Decision.NOT_REGISTERED;
            }
            // M05-005：无基线的共享类显式放行并计数，不许隐式通过
            exemptNoBaseline++;
            if (exemptSamples.size() < 20) {
                exemptSamples.add(internalName);
            }
            return Decision.EXEMPT_NO_BASELINE;
        }

        String actual = ApprovalEngine.sha1(bytes == null ? new byte[0] : bytes);
        if (!actual.equalsIgnoreCase(approval.baselineSha1)) {
            reject(internalName, "字节与基线不一致");
            return Decision.HASH_MISMATCH;
        }

        allowed++;
        return Decision.ALLOW;
    }

    /**
     * 记录一次拒绝
     *
     * @param className 类名
     * @param reason    原因
     */
    private void reject(String className, String reason) {
        rejected++;
        if (rejectSamples.size() < 20) {
            rejectSamples.add(className + "（" + reason + "）");
        }
    }

    /**
     * 放行数
     *
     * @return 放行数
     */
    public int allowedCount() {
        return allowed;
    }

    /**
     * 拒绝数
     *
     * @return 拒绝数
     */
    public int rejectedCount() {
        return rejected;
    }

    /**
     * 拒绝样例
     *
     * @return 最多 20 条
     */
    public List<String> rejectSamples() {
        return List.copyOf(rejectSamples);
    }

    /**
     * 无基线共享类的放行数（M05-005）
     *
     * @return 计数
     */
    public int exemptNoBaselineCount() {
        return exemptNoBaseline;
    }

    /**
     * 无基线共享类样例（M05-005）
     *
     * @return 最多 20 条
     */
    public List<String> exemptSamples() {
        return List.copyOf(exemptSamples);
    }

    /**
     * 一行摘要，供日志使用
     *
     * @return 形如 审批通过 123 / 拒绝 1 / 无基线放行 12
     */
    public String summary() {
        return "审批通过 " + allowed + " / 拒绝 " + rejected
                + " / 无基线放行 " + exemptNoBaseline;
    }
}
