package com.newfogl.loader.approval;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ApprovalPlan - 审批单
 *
 * 文档依据：11 号文档 3.4 节（审批单是预检的输出、运行期的输入）
 *
 * 职责：
 *   · 持有本次启动允许定义的全部共享类及其基线哈希
 *   · 持有按模组汇总的修改统计
 *   · 持有审批单指纹，供运行期校验审批单与基线是否一致
 *
 * 不负责：
 *   · 读写文件（由 ApprovalPlanWriter / ApprovalPlanReader 负责）
 *   · 生成内容（由 ApprovalEngine 负责）
 *
 * 依赖：
 *   · ClassApproval / TransformStep - 审批内容
 *
 * 被依赖：
 *   · RuntimeApprovalGate - 校验基线哈希
 *   · GameBootstrap - 取 Mixin 目标、启用审批
 *   · ApprovalPlanWriter / Reader - 读写审批单
 *
 * 数据结构：
 *   · classes 以类内部名为键，值为 ClassApproval
 *   · mods 为按模组汇总的统计，顺序与扫描顺序一致
 *   · externalTargets 是"目标不在基线里"的请求编号：混入别的模组是合法用法，
 *     它们不需要写进 classes，但也不能悄悄丢掉，单独列出便于核对
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalPlan {

    /** 游戏版本，防止拿错审批单 */
    public final String gameVersion;
    /** 审批单指纹 */
    public final String fingerprint;
    /** 类内部名 → 审批 */
    private final Map<String, ClassApproval> classes;
    /** 按模组汇总 */
    private final List<ModApproval> mods;
    /** 目标不在基线里的请求编号 */
    private final List<String> externalTargets;

    public ApprovalPlan(String gameVersion, String fingerprint,
                        Map<String, ClassApproval> classes) {
        this(gameVersion, fingerprint, classes, List.of(), List.of());
    }

    public ApprovalPlan(String gameVersion, String fingerprint,
                        Map<String, ClassApproval> classes,
                        List<ModApproval> mods, List<String> externalTargets) {
        this.gameVersion = gameVersion == null ? "" : gameVersion;
        this.fingerprint = fingerprint == null ? "" : fingerprint;
        this.classes = classes == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(classes);
        this.mods = mods == null ? List.of() : List.copyOf(mods);
        this.externalTargets = externalTargets == null
                ? List.of() : List.copyOf(externalTargets);
    }

    /**
     * 取某个类的审批
     *
     * @param className 类内部名
     * @return 审批；未登记返回 null
     */
    public ClassApproval get(String className) {
        return classes.get(className);
    }

    /**
     * 登记总数
     *
     * @return 类数量
     */
    public int size() {
        return classes.size();
    }

    /**
     * 只读视图
     *
     * @return 类内部名 → 审批
     */
    public Map<String, ClassApproval> entries() {
        return Collections.unmodifiableMap(classes);
    }

    /**
     * 按模组汇总
     *
     * @return 模组统计列表
     */
    public List<ModApproval> mods() {
        return mods;
    }

    /**
     * 目标不在基线里的请求编号
     *
     * @return 请求编号列表
     */
    public List<String> externalTargets() {
        return externalTargets;
    }

    /**
     * 某房间需要过 Mixin 的目标类
     *
     * 文档依据：11 号文档 3.4 节（审批单是运行期的输入）、3.6 节（按步骤执行）
     *
     * 只取裁决为通过、且类型为 MIXIN 的步骤；被拒步骤不参与运行期修改。
     *
     * @param loader 房间键；为空表示不限房间
     * @return 目标类内部名集合，按审批单顺序
     */
    public Set<String> collectMixinTargets(String loader) {
        Set<String> targets = new LinkedHashSet<>();
        for (Map.Entry<String, ClassApproval> entry : classes.entrySet()) {
            for (TransformStep step : entry.getValue().approvedSteps()) {
                if (step.kind == TransformKind.MIXIN
                        && (loader == null || step.loader.equalsIgnoreCase(loader))) {
                    targets.add(entry.getKey());
                    break;
                }
            }
        }
        return targets;
    }

    /**
     * 全部步骤数（含被拒步骤）
     *
     * @return 步骤总数
     */
    public int stepCount() {
        int count = 0;
        for (ClassApproval approval : classes.values()) {
            count += approval.steps.size();
        }
        return count;
    }
}
