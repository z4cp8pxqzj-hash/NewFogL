package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * ApprovalPlanSelfTest - 从扫描结果生成审批单的离线自检
 *
 * 文档依据：11 号文档 3.3 节（转换请求）、3.4 节（审批单结构）、3.9 节（排序）
 *
 * 职责：
 *   · 用真实模组跑一遍"扫描 → 生成审批单 → 写盘 → 读回"
 *   · 校验：类数与基线一致、步骤数与"目标在基线的请求数"一致、模组汇总不丢请求
 *   · 校验：外部目标单独列出、类内步骤按优先级排序且序号连续、指纹可复现
 *
 * 不负责：
 *   · 运行期按步骤应用（由 MixinEngine 执行，不在自检范围）
 *   · 真实启动
 *
 * 依赖：
 *   · TransformScanner - 生成转换请求
 *   · ApprovalEngine / Writer / Reader - 生成、写盘、读回审批单
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.ApprovalPlanSelfTest \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;srg jar&gt; &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部断言通过
 *   · 审批单写在临时目录，跑完删除
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalPlanSelfTest {

    private static int passed;
    private static int failed;

    private ApprovalPlanSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.out.println("用法: ApprovalPlanSelfTest "
                    + "<intermediary jar> <libraries 目录> <srg jar> <模组 jar...>");
            System.exit(1);
        }

        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);
        List<Path> jars = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (Files.isRegularFile(jar)) {
                jars.add(jar);
            }
        }

        IntermediaryToOfficialMappings chain;
        Map<String, ClassHierarchy.Node> base;
        try {
            chain = IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
            base = ClassHierarchy.load(srgJar);
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 输入载入失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        TransformScanner.Result scan = TransformScanner.scan(jars, "fabric", chain, base);
        System.out.println(String.format(Locale.ROOT,
                "[扫描] jar %d，配置 %d，混入类 %d，请求 %d（通过 %d / 拒绝 %d / 无法验证 %d）",
                scan.stats.jars, scan.stats.configs, scan.stats.mixinClasses,
                scan.requests.size(), scan.stats.approved, scan.stats.rejected,
                scan.stats.unverified));

        Path dir = Files.createTempDirectory("newfog-plan-");
        try {
            ApprovalPlan plan = ApprovalEngine.build(
                    srgJar, "1.20.1", java.util.List.of(),
                    scan.requests, scan.modJars, scan.modVersions);
            Path file = ApprovalPlanWriter.write(dir, plan);
            ApprovalPlan reloaded = ApprovalPlanReader.read(file);

            // 期望值：目标在基线的请求数
            int expectedSteps = 0;
            int expectedExternal = 0;
            Map<String, Integer> modTotals = new HashMap<>();
            Map<String, Integer> modApproved = new HashMap<>();
            for (TransformRequest request : scan.requests) {
                if (base.containsKey(request.targetClass)) {
                    expectedSteps++;
                } else {
                    expectedExternal++;
                }
                modTotals.merge(request.modId, 1, Integer::sum);
                if (request.verdict.isAllowed()) {
                    modApproved.merge(request.modId, 1, Integer::sum);
                }
            }

            int approvedSteps = 0;
            int rejectedSteps = 0;
            for (ClassApproval approval : plan.entries().values()) {
                for (TransformStep step : approval.steps) {
                    if (step.verdict.isAllowed()) {
                        approvedSteps++;
                    } else {
                        rejectedSteps++;
                    }
                }
            }

            System.out.println(String.format(Locale.ROOT,
                    "[审批单] 类 %d / 步骤 %d（通过 %d，拒绝 %d）/ 模组 %d / 外部目标 %d / 指纹 %s",
                    plan.size(), plan.stepCount(), approvedSteps, rejectedSteps,
                    plan.mods().size(), plan.externalTargets().size(),
                    plan.fingerprint.substring(0, 8)));
            for (ModApproval mod : plan.mods()) {
                if (mod.rejected > 0) {
                    System.out.println("        部分降级: " + mod.modId + " 通过 "
                            + mod.approved + "/" + mod.total + "（" + mod.state + "）");
                }
            }

            check("类数与基线一致", plan.size() == base.size());
            check("步骤数与基线内目标数一致", plan.stepCount() == expectedSteps);
            check("外部目标数与基线外目标数一致",
                    plan.externalTargets().size() == expectedExternal);
            check("模组汇总覆盖全部请求", sumTotal(plan.mods()) == scan.requests.size());
            check("模组通过数与扫描一致", sumApproved(plan.mods()) == scan.stats.approved);
            check("每个模组的总数与请求一致", samePerMod(plan.mods(), modTotals));
            check("每个模组的通过数与请求一致", sameApproved(plan.mods(), modApproved));
            check("类内步骤序号连续且按优先级排序", stepsOrdered(plan));

            check("读回后类数一致", reloaded.size() == plan.size());
            check("读回后步骤数一致", reloaded.stepCount() == plan.stepCount());
            check("读回后模组数一致", reloaded.mods().size() == plan.mods().size());
            check("读回后外部目标一致",
                    reloaded.externalTargets().equals(plan.externalTargets()));
            check("读回后指纹一致", reloaded.fingerprint.equals(plan.fingerprint));

            ApprovalPlan again = ApprovalEngine.build(
                    srgJar, "1.20.1", java.util.List.of(),
                    scan.requests, scan.modJars, scan.modVersions);
            check("两次生成指纹可复现", again.fingerprint.equals(plan.fingerprint));

            // 运行期只按 loader 取通过的目标（GameBootstrap 用它限定 Mixin 名单）
            Set<String> expectedMixin = new LinkedHashSet<>();
            for (TransformRequest request : scan.requests) {
                if (request.verdict.isAllowed() && request.kind == TransformKind.MIXIN
                        && base.containsKey(request.targetClass)) {
                    expectedMixin.add(request.targetClass);
                }
            }
            Set<String> actualMixin = plan.collectMixinTargets("fabric");
            System.out.println("[Mixin] 目标类 " + actualMixin.size()
                    + " 个（通配 " + plan.collectMixinTargets(null).size() + " 个）");
            check("Mixin 目标与通过的基线内请求一致",
                    actualMixin.equals(expectedMixin));
            check("其他房间没有 Mixin 目标", plan.collectMixinTargets("forge").isEmpty());

            // 运行期要把配置名登记给 Mixin 引擎：请求里出现的每个配置都必须列得出来
            List<String> configs = TransformScanner.collectConfigNames(jars);
            Set<String> missingConfigs = new LinkedHashSet<>();
            for (TransformRequest request : scan.requests) {
                if (!configs.contains(request.source)) {
                    missingConfigs.add(request.source);
                }
            }
            System.out.println("[配置] 运行期可登记 " + configs.size() + " 份");
            check("请求引用的配置都能被运行期列出", missingConfigs.isEmpty());

            if (approvedSteps > 0) {
                TransformStep sample = firstApproved(plan);
                if (sample != null) {
                    System.out.println("        示例步骤: " + sample.requestId
                            + " → " + sample.target + "（" + sample.verdict + "）");
                }
            }
        } finally {
            deleteTree(dir);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 汇总模组总数
     *
     * @param mods 模组统计
     * @return 总数
     */
    private static int sumTotal(List<ModApproval> mods) {
        int total = 0;
        for (ModApproval mod : mods) {
            total += mod.total;
        }
        return total;
    }

    /**
     * 汇总模组通过数
     *
     * @param mods 模组统计
     * @return 通过数
     */
    private static int sumApproved(List<ModApproval> mods) {
        int total = 0;
        for (ModApproval mod : mods) {
            total += mod.approved;
        }
        return total;
    }

    /**
     * 逐模组核对总数
     *
     * @param mods     模组统计
     * @param expected 期望值
     * @return 全部一致返回 true
     */
    private static boolean samePerMod(List<ModApproval> mods, Map<String, Integer> expected) {
        if (mods.size() != expected.size()) {
            return false;
        }
        for (ModApproval mod : mods) {
            Integer value = expected.get(mod.modId);
            if (value == null || value != mod.total) {
                return false;
            }
        }
        return true;
    }

    /**
     * 逐模组核对通过数
     *
     * @param mods     模组统计
     * @param expected 期望值
     * @return 全部一致返回 true
     */
    private static boolean sameApproved(List<ModApproval> mods, Map<String, Integer> expected) {
        for (ModApproval mod : mods) {
            int value = expected.getOrDefault(mod.modId, 0);
            if (value != mod.approved) {
                return false;
            }
        }
        return true;
    }

    /**
     * 核对类内步骤序号与排序
     *
     * @param plan 审批单
     * @return 全部合规返回 true
     */
    private static boolean stepsOrdered(ApprovalPlan plan) {
        for (ClassApproval approval : plan.entries().values()) {
            int expected = 1;
            int lastPriority = Integer.MIN_VALUE;
            for (TransformStep step : approval.steps) {
                if (step.step != expected || step.priority < lastPriority) {
                    return false;
                }
                expected++;
                lastPriority = step.priority;
            }
        }
        return true;
    }

    /**
     * 取第一条通过的步骤
     *
     * @param plan 审批单
     * @return 步骤；没有返回 null
     */
    private static TransformStep firstApproved(ApprovalPlan plan) {
        for (ClassApproval approval : plan.entries().values()) {
            for (TransformStep step : approval.steps) {
                if (step.verdict.isAllowed()) {
                    return step;
                }
            }
        }
        return null;
    }

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不影响结论
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }
}
