package com.newfogl.loader.approval;

import com.newfogl.loader.sandbox.RuntimeApprovalGate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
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

        ApprovalPlan plan = ApprovalEngine.buildBaseline(baseJar, "1.20.1");
        System.out.println("[规模] 审批单类数 " + plan.size()
                + "，指纹 " + plan.fingerprint.substring(0, 12));

        ApprovalPlan rebuilt = ApprovalEngine.buildBaseline(baseJar, "1.20.1");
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

        finish();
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
