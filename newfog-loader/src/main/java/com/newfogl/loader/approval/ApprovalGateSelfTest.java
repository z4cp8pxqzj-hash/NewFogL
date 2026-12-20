package com.newfogl.loader.approval;

import com.newfogl.loader.sandbox.RuntimeApprovalGate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ApprovalGateSelfTest - 审批单与运行期关卡的离线自检
 *
 * 文档依据：11 号文档 3.4 节（审批单）、3.6 节（运行期审批）
 *
 * 职责：
 *   · 从基线 jar 生成审批单，验证写入 / 读取往返一致（类数、指纹）
 *   · 验证关卡的四种判定：放行、未登记、哈希不一致、审批单无效
 *   · 验证指纹稳定：同一基线重复生成结果一致
 *
 * 不负责：
 *   · 启动游戏
 *   · Mixin / coremod 步骤的应用（当前步骤集为空）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.ApprovalGateSelfTest &lt;基线 jar&gt; &lt;工作目录&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部通过
 *   · 抽样类固定为 net/minecraft/client/main/Main，基线里必有
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalGateSelfTest {

    /** 抽样类：主类一定在基线里 */
    private static final String SAMPLE = "net/minecraft/client/main/Main";

    private static int passed;
    private static int failed;

    private ApprovalGateSelfTest() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.out.println("用法: ApprovalGateSelfTest <基线 jar> <工作目录>");
            System.exit(1);
        }

        Path baseJar = Path.of(args[0]);
        Path workDir = Path.of(args[1]);
        check("基线 jar 存在", Files.isRegularFile(baseJar));
        if (!Files.isRegularFile(baseJar)) {
            finish();
            return;
        }
        Files.createDirectories(workDir);

        ApprovalPlan plan = ApprovalEngine.buildBaseline(
                baseJar, "1.20.1", java.util.List.of());
        System.out.println("[规模] 审批单类数 " + plan.size()
                + "，指纹 " + plan.fingerprint.substring(0, 12));

        ApprovalPlan rebuilt = ApprovalEngine.buildBaseline(
                baseJar, "1.20.1", java.util.List.of());
        check("指纹稳定（同基线重复生成一致）",
                plan.fingerprint.equals(rebuilt.fingerprint));

        Path file = ApprovalPlanWriter.write(workDir, plan);
        ApprovalPlan loaded = ApprovalPlanReader.read(file);
        check("往返类数一致（" + plan.size() + " → " + loaded.size() + "）",
                plan.size() == loaded.size());
        check("往返指纹一致", plan.fingerprint.equals(loaded.fingerprint));

        byte[] mainBytes = readEntry(baseJar, SAMPLE + ".class");
        check("抽样类可读: " + SAMPLE, mainBytes != null);
        if (mainBytes == null) {
            finish();
            return;
        }

        RuntimeApprovalGate gate = new RuntimeApprovalGate(loaded);
        check("基线字节放行",
                gate.check(SAMPLE, mainBytes) == RuntimeApprovalGate.Decision.ALLOW);

        byte[] tampered = mainBytes.clone();
        tampered[tampered.length / 2] ^= 0xFF;
        check("篡改字节被拒（HASH_MISMATCH）",
                gate.check(SAMPLE, tampered)
                        == RuntimeApprovalGate.Decision.HASH_MISMATCH);

        check("未登记类被拒（NOT_REGISTERED）",
                gate.check("net/minecraft/NotInBaseline", mainBytes)
                        == RuntimeApprovalGate.Decision.NOT_REGISTERED);

        RuntimeApprovalGate noPlan = new RuntimeApprovalGate(null);
        check("无审批单时拒绝（PLAN_INVALID）",
                noPlan.check(SAMPLE, mainBytes)
                        == RuntimeApprovalGate.Decision.PLAN_INVALID);

        System.out.println("[统计] " + gate.summary() + "；样例 "
                + gate.rejectSamples().size() + " 条");
        check("计数为 放行 1 / 拒绝 2",
                gate.allowedCount() == 1 && gate.rejectedCount() == 2);

        // M05-005（11 号文档 3.2 / 3.6 节）：无基线的共享类必须显式判定并计数
        RuntimeApprovalGate exemptGate = new RuntimeApprovalGate(loaded);
        check("无基线共享类显式放行（EXEMPT_NO_BASELINE）",
                exemptGate.check("org/objectweb/asm/ClassReader", mainBytes, false)
                        == RuntimeApprovalGate.Decision.EXEMPT_NO_BASELINE);
        check("无基线原版类仍然拒绝（NOT_REGISTERED）",
                exemptGate.check(SAMPLE + "2", mainBytes, true)
                        == RuntimeApprovalGate.Decision.NOT_REGISTERED);
        check("无基线计数与样例齐备（1 条）",
                exemptGate.exemptNoBaselineCount() == 1
                        && exemptGate.exemptSamples().size() == 1);
        System.out.println("[统计] " + exemptGate.summary());

        dependencySkipChecks(baseJar);
        finalHashChecks();
        noRequestCheck();

        finish();
    }

    /**
     * M06-004：依赖传播（11 号文档 3.5 节 SKIPPED）
     *
     * 用例从裁决定义构造，不针对任何真实模组：
     *   · A 依赖被拒的 B            → A 变 SKIPPED
     *   · C 依赖被跳过的 A          → C 变 SKIPPED（传递）
     *   · D 依赖不存在的编号        → D 变 SKIPPED
     *   · E 依赖通过的 B            → E 保持 APPROVED
     *   · F 与 G 互相依赖           → 两条都变 SKIPPED（成环）
     *
     * @param baseJar 基线 jar
     * @throws IOException 读取失败
     */
    private static void dependencySkipChecks(Path baseJar) throws IOException {
        String target = SAMPLE;
        List<TransformRequest> requests = List.of(
                req("R-B", target, TransformVerdict.REJECTED, "注入点不成立", List.of()),
                req("R-A", target, TransformVerdict.APPROVED, "", List.of("R-B")),
                req("R-C", target, TransformVerdict.APPROVED, "", List.of("R-A")),
                req("R-D", target, TransformVerdict.APPROVED, "", List.of("R-不存在")),
                req("R-E", target, TransformVerdict.APPROVED, "", List.of("R-B2")),
                req("R-B2", target, TransformVerdict.APPROVED, "", List.of()),
                req("R-F", target, TransformVerdict.APPROVED, "", List.of("R-G")),
                req("R-G", target, TransformVerdict.APPROVED, "", List.of("R-F")));

        ApprovalPlan plan = ApprovalEngine.build(baseJar, "1.20.1", List.of(),
                requests, java.util.Map.of(), java.util.Map.of());
        ClassApproval approval = plan.get(target);
        java.util.Map<String, TransformVerdict> verdicts = new java.util.LinkedHashMap<>();
        for (TransformStep step : approval.steps) {
            verdicts.put(step.requestId, step.verdict);
        }
        System.out.println("[依赖传播] 步骤 " + approval.steps.size()
                + " 跳过 " + plan.skippedStepCount()
                + "；样例 " + plan.skippedSamples());
        check("依赖被拒的请求改判 SKIPPED", verdicts.get("R-A") == TransformVerdict.SKIPPED);
        check("跳过沿依赖链传递", verdicts.get("R-C") == TransformVerdict.SKIPPED);
        check("依赖不存在的请求改判 SKIPPED", verdicts.get("R-D") == TransformVerdict.SKIPPED);
        check("依赖通过的请求保持 APPROVED",
                verdicts.get("R-E") == TransformVerdict.APPROVED);
        check("依赖成环的请求全部 SKIPPED",
                verdicts.get("R-F") == TransformVerdict.SKIPPED
                        && verdicts.get("R-G") == TransformVerdict.SKIPPED);
        check("被拒请求本身不被改写",
                verdicts.get("R-B") == TransformVerdict.REJECTED);
        check("跳过数与用例一致（5）", plan.skippedStepCount() == 5);
    }

    /**
     * M06-003（11 号文档 3.4 节 finalHash）：由基线与通过步骤推导
     */
    private static void finalHashChecks() {
        String baseline = "aa";
        ClassApproval none = new ClassApproval("net/minecraft/A", baseline, List.of());
        check("无步骤时 finalHash 等于基线", none.finalHash.equals(baseline));

        ClassApproval chained = new ClassApproval("net/minecraft/B", baseline, List.of(
                step(1, TransformVerdict.APPROVED, "11"),
                step(2, TransformVerdict.REJECTED, "22"),
                step(3, TransformVerdict.APPROVED, "33")));
        check("finalHash 取最后一条 APPROVED 的 hashAfter",
                chained.finalHash.equals("33") && !chained.hasUnverifiedStepHash());

        ClassApproval missing = new ClassApproval("net/minecraft/C", baseline, List.of(
                step(1, TransformVerdict.APPROVED, ""),
                step(2, TransformVerdict.APPROVED, "44")));
        check("缺 hashAfter 时 finalHash 为空且必须计数",
                missing.finalHash.isEmpty() && missing.hasUnverifiedStepHash());

        ClassApproval onlyRejected = new ClassApproval("net/minecraft/D", baseline, List.of(
                step(1, TransformVerdict.REJECTED, "55")));
        check("全被拒时 finalHash 仍是基线", onlyRejected.finalHash.equals(baseline));
    }

    /**
     * M06-015（11 号文档 3.4 节模组状态）：零请求不算"正常"
     */
    private static void noRequestCheck() {
        ModApproval empty = new ModApproval("m", "fabric", "", "", 0, 0, 0);
        check("零请求模组状态为 无修改请求",
                empty.state.equals(ModApproval.STATE_NO_REQUEST));
        check("全部通过仍是 正常",
                new ModApproval("m", "fabric", "", "", 3, 3, 0).state
                        .equals(ModApproval.STATE_OK));
        check("部分通过仍是 部分降级",
                new ModApproval("m", "fabric", "", "", 3, 1, 2).state
                        .equals(ModApproval.STATE_PARTIAL));
        check("全被拒仍是 失效",
                new ModApproval("m", "fabric", "", "", 3, 0, 3).state
                        .equals(ModApproval.STATE_DEAD));
    }

    /**
     * 造一条请求（自检用）
     */
    private static TransformRequest req(String id, String target,
                                        TransformVerdict verdict, String reason,
                                        List<String> dependencies) {
        return new TransformRequest(id, "selftest", "fabric", TransformKind.MIXIN,
                target, "", "mixins.selftest.json", 1000, "", dependencies, verdict, reason);
    }

    /**
     * 造一条步骤（自检用）
     */
    private static TransformStep step(int index, TransformVerdict verdict, String hashAfter) {
        return new TransformStep(index, "R-" + index, "selftest", "fabric",
                TransformKind.MIXIN, SAMPLE, 1000, verdict, "", hashAfter);
    }

    /**
     * 从 jar 读一个条目
     *
     * @param jar  jar
     * @param name 条目名
     * @return 字节；不存在返回 null
     */
    private static byte[] readEntry(Path jar, String name) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }
    }

    /**
     * 输出结论并退出
     */
    private static void finish() {
        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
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
