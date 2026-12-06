package com.newfogl.loader.sandbox;

import com.newfogl.loader.approval.ApprovalEngine;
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
        PLAN_INVALID
    }

    private final ApprovalPlan plan;

    private int allowed;
    private int rejected;
    private final List<String> rejectSamples = new ArrayList<>();

    /**
     * @param plan 审批单；为 null 表示不启用审批（旧路径）
     */
    public RuntimeApprovalGate(ApprovalPlan plan) {
        this.plan = plan;
    }

    /**
     * 判定一个类能否定义
     *
     * @param className 类内部名，形如 net/minecraft/client/Main
     * @param bytes     即将定义的字节
     * @return 判定结果
     */
    public Decision check(String className, byte[] bytes) {
        // 调用方传的是 JVM 二进制名（net.minecraft.client.Main），
        // 审批单按内部名（net/minecraft/client/Main）建键，这里统一
        String internalName = className.replace('.', '/');

        if (plan == null || plan.fingerprint.isEmpty()) {
            reject(internalName, "审批单无效");
            return Decision.PLAN_INVALID;
        }

        ClassApproval approval = plan.get(internalName);
        if (approval == null) {
            reject(internalName, "未在审批单登记");
            return Decision.NOT_REGISTERED;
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
     * 一行摘要，供日志使用
     *
     * @return 形如 审批通过 123 / 拒绝 1
     */
    public String summary() {
        return "审批通过 " + allowed + " / 拒绝 " + rejected;
    }
}
