package com.newfogl.loader.approval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ApprovalEngine - 审批单生成
 *
 * 文档依据：11 号文档 3.3 节（转换请求）、3.4 节（审批单）、3.5 节（裁决）
 *
 * 职责：
 *   · 扫描基线 jar，为每个类登记基线哈希
 *   · 计算审批单指纹（所有类名 + 哈希的稳定摘要）
 *   · 把收集到的转换请求按类归并成步骤
 *
 * 不负责：
 *   · 试用与冲突检测（接入 Mixin 时再加，文档 3.5 的试用进程属于那一步）
 *   · 写入文件（由 ApprovalPlanWriter 负责）
 *
 * 被依赖：
 *   · PreTransformStage - 预转换完成后生成审批单
 *   · ApprovalGateSelfTest - 离线验证
 *
 * 第一阶段的范围：
 *   · 只有基线哈希，没有任何步骤；也就是说"原版类保持原样"是被批准的状态
 *   · Mixin / coremod 接入后才会有 APPROVED 步骤，届时运行期按步骤应用
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalEngine {

    private ApprovalEngine() {
    }

    /**
     * 从基线 jar 生成审批单
     *
     * @param baseJar     基线 jar（共享父将要读取的那一份）
     * @param gameVersion 游戏版本
     * @return 审批单
     * @throws IOException 读取失败
     */
    public static ApprovalPlan buildBaseline(Path baseJar, String gameVersion)
            throws IOException {
        Map<String, String> hashes = baselineHashes(baseJar);

        Map<String, ClassApproval> classes = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            classes.put(entry.getKey(),
                    new ClassApproval(entry.getKey(), entry.getValue(), List.of()));
        }

        return new ApprovalPlan(gameVersion, fingerprintOf(hashes), classes);
    }

    /**
     * 从基线 jar 与转换请求生成审批单
     *
     * 文档依据：11 号文档 3.4 节（ClassApproval / TransformStep / ModApproval）、
     *           3.9 节（排序依据：优先级，然后按编号保证可复现）
     *
     * 规则：
     *   · 目标类在基线里的请求 → 按类归并成步骤，类内按 priority 升序、再按 requestId
     *   · 目标不在基线里的请求 → 记进 externalTargets（混入别的模组是合法用法，不能丢）
     *   · 每个模组的 总数 / 通过 / 拒绝 汇总成 ModApproval，jarHash 拿不到时留空
     *
     * @param baseJar     基线 jar
     * @param gameVersion 游戏版本
     * @param requests    扫描出的转换请求
     * @param modJars     模组 id → jar；可为空，为空时 jarHash 留空
     * @return 审批单
     * @throws IOException 读取失败
     */
    public static ApprovalPlan build(Path baseJar, String gameVersion,
                                     List<TransformRequest> requests,
                                     Map<String, Path> modJars) throws IOException {
        Map<String, String> hashes = baselineHashes(baseJar);

        Map<String, List<TransformRequest>> byClass = new LinkedHashMap<>();
        Map<String, int[]> perMod = new LinkedHashMap<>();
        Map<String, String> loaderOfMod = new LinkedHashMap<>();
        List<String> externalTargets = new ArrayList<>();

        for (TransformRequest request : requests) {
            int[] counts = perMod.computeIfAbsent(request.modId, key -> new int[2]);
            counts[0]++;
            if (request.verdict.isAllowed()) {
                counts[1]++;
            }
            loaderOfMod.putIfAbsent(request.modId, request.loader);

            if (hashes.containsKey(request.targetClass)) {
                byClass.computeIfAbsent(request.targetClass, key -> new ArrayList<>())
                        .add(request);
            } else {
                externalTargets.add(request.requestId);
            }
        }

        Map<String, ClassApproval> classes = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            List<TransformRequest> classRequests = byClass.get(entry.getKey());
            List<TransformStep> steps = new ArrayList<>();
            if (classRequests != null) {
                classRequests.sort((left, right) -> {
                    int byPriority = Integer.compare(left.priority, right.priority);
                    return byPriority != 0
                            ? byPriority : left.requestId.compareTo(right.requestId);
                });
                for (int i = 0; i < classRequests.size(); i++) {
                    steps.add(TransformStep.of(i + 1, classRequests.get(i)));
                }
            }
            classes.put(entry.getKey(),
                    new ClassApproval(entry.getKey(), entry.getValue(), steps));
        }

        List<ModApproval> mods = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : perMod.entrySet()) {
            String modId = entry.getKey();
            int total = entry.getValue()[0];
            int approved = entry.getValue()[1];
            Path jar = modJars == null ? null : modJars.get(modId);
            String jarHash = jar == null ? "" : sha1(java.nio.file.Files.readAllBytes(jar));
            mods.add(new ModApproval(modId, loaderOfMod.get(modId), jarHash,
                    total, approved, total - approved));
        }

        return new ApprovalPlan(gameVersion, fingerprintOf(hashes), classes,
                mods, externalTargets);
    }

    /**
     * 读基线 jar 的类哈希
     *
     * @param baseJar 基线 jar
     * @return 类内部名 → SHA-1
     * @throws IOException 读取失败
     */
    private static Map<String, String> baselineHashes(Path baseJar) throws IOException {
        Map<String, String> hashes = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(baseJar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                String className = entry.getName()
                        .substring(0, entry.getName().length() - ".class".length());
                hashes.put(className, sha1(data));
            }
        }
        return hashes;
    }

    /**
     * 计算审批单指纹
     *
     * 排序后再摘要，保证同一批类不同写入顺序得到同一指纹。
     *
     * @param hashes 类名 → 哈希
     * @return 十六进制 SHA-1
     */
    private static String fingerprintOf(Map<String, String> hashes) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            lines.add(entry.getKey() + ' ' + entry.getValue());
        }
        lines.sort(String::compareTo);

        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append(line).append('\n');
        }
        return sha1(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 计算 SHA-1
     *
     * @param data 字节
     * @return 十六进制小写
     */
    public static String sha1(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] sum = digest.digest(data);
            StringBuilder sb = new StringBuilder(sum.length * 2);
            for (byte b : sum) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-1 是 JDK 必备算法，缺失属于运行环境损坏
            throw new IllegalStateException("JDK 缺少 SHA-1", e);
        }
    }
}
