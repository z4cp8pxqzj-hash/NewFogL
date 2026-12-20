package com.newfogl.loader.approval;

import java.util.ArrayList;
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

    /** 审批单格式版本（写单时的 ApprovalFingerprint.PLAN_VERSION） */
    public final int planVersion;
    /** 游戏版本，防止拿错审批单 */
    public final String gameVersion;
    /** 三家加载器版本，随单写盘、运行期重算指纹用（M06-002） */
    public final List<String> loaderVersions;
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
        this(ApprovalFingerprint.PLAN_VERSION, gameVersion, List.of(),
                fingerprint, classes, List.of(), List.of());
    }

    public ApprovalPlan(String gameVersion, String fingerprint,
                        Map<String, ClassApproval> classes,
                        List<ModApproval> mods, List<String> externalTargets) {
        this(ApprovalFingerprint.PLAN_VERSION, gameVersion, List.of(),
                fingerprint, classes, mods, externalTargets);
    }

    /**
     * 全参构造（M06-002：planVersion + loaderVersions 随单走盘，
     * 供运行期按 11 号文档 3.4 节算法重算指纹比对）
     *
     * @param planVersion 审批单格式版本：生成侧传
     *                    ApprovalFingerprint.PLAN_VERSION，读回侧传
     *                    单内记录的值——planVersion 参与指纹输入，
     *                    任何字段（含它自身）被篡改都会导致重算
     *                    结果与单内指纹不一致
     */
    public ApprovalPlan(int planVersion, String gameVersion,
                        List<String> loaderVersions,
                        String fingerprint, Map<String, ClassApproval> classes,
                        List<ModApproval> mods, List<String> externalTargets) {
        this.planVersion = planVersion;
        this.gameVersion = gameVersion == null ? "" : gameVersion;
        this.loaderVersions = loaderVersions == null
                ? List.of() : List.copyOf(loaderVersions);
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

    /**
     * 依赖传播导致跳过的步骤数（M06-004，11 号文档 3.5 节 SKIPPED）
     *
     * @return 裁决为 SKIPPED 的步骤数
     */
    public int skippedStepCount() {
        int count = 0;
        for (ClassApproval approval : classes.values()) {
            for (TransformStep step : approval.steps) {
                if (step.verdict == TransformVerdict.SKIPPED) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * 依赖传播跳过的样例（最多 5 条，AGENTS 6.1 第 4 条）
     *
     * @return 样例列表，按审批单顺序
     */
    public List<String> skippedSamples() {
        List<String> samples = new ArrayList<>();
        for (Map.Entry<String, ClassApproval> entry : classes.entrySet()) {
            for (TransformStep step : entry.getValue().steps) {
                if (step.verdict != TransformVerdict.SKIPPED) {
                    continue;
                }
                samples.add(entry.getKey() + "（步骤 " + step.step + " " + step.requestId
                        + "：" + step.reason + "）");
                if (samples.size() >= 5) {
                    return samples;
                }
            }
        }
        return samples;
    }

    /**
     * 有通过步骤但缺执行后哈希的类数（M06-003，AGENTS 6.1 第 4 条不得静默降级）
     *
     * 试用 TransformTrial 尚未实现，finalHash 推不出来时必须计数并给样例，
     * 不能让"步骤存在、结果未知"混在正常审批单里
     *
     * @return 类数量
     */
    public int unverifiedStepHashCount() {
        int count = 0;
        for (ClassApproval approval : classes.values()) {
            if (approval.hasUnverifiedStepHash()) {
                count++;
            }
        }
        return count;
    }

    /**
     * 缺少执行后哈希的类样例（最多 5 条，AGENTS 6.1 第 4 条）
     *
     * @return 样例列表，按审批单顺序
     */
    public List<String> unverifiedStepHashSamples() {
        List<String> samples = new ArrayList<>();
        for (Map.Entry<String, ClassApproval> entry : classes.entrySet()) {
            ClassApproval approval = entry.getValue();
            if (!approval.hasUnverifiedStepHash()) {
                continue;
            }
            TransformStep step = approval.approvedSteps().get(0);
            samples.add(entry.getKey() + "（步骤 " + step.step + " " + step.requestId
                    + " 无 hashAfter）");
            if (samples.size() >= 5) {
                break;
            }
        }
        return samples;
    }
}
