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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
     * @param baseJar        基线 jar（共享父将要读取的那一份）
     * @param gameVersion    游戏版本
     * @param loaderVersions 三家加载器版本，进指纹（11 号文档 3.4 节）
     * @return 审批单
     * @throws IOException 读取失败
     */
    public static ApprovalPlan buildBaseline(Path baseJar, String gameVersion,
                                              List<String> loaderVersions)
            throws IOException {
        Map<String, String> hashes = baselineHashes(baseJar);

        Map<String, ClassApproval> classes = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            classes.put(entry.getKey(),
                    new ClassApproval(entry.getKey(), entry.getValue(), List.of()));
        }

        // M06-002：按 11 号文档 3.4 节算法算指纹（无模组场景）
        String fingerprint = ApprovalFingerprint.compute(
                gameVersion, loaderVersions, List.of(),
                ApprovalFingerprint.PLAN_VERSION);
        return new ApprovalPlan(ApprovalFingerprint.PLAN_VERSION, gameVersion,
                loaderVersions, fingerprint, classes, List.of(), List.of());
    }

    /**
     * 从基线 jar 与转换请求生成审批单
     *
     * 文档依据：11 号文档 3.4 节（ClassApproval / TransformStep / ModApproval、
     *           指纹算法）、3.9 节（排序依据：优先级，然后按编号保证可复现）
     *
     * 规则：
     *   · 先做依赖传播（M06-004，11 号文档 3.5 节 SKIPPED）：依赖被拒 /
     *     无法验证 / 成环的请求改成 SKIPPED，理由写清依赖了谁
     *   · 目标类在基线里的请求 → 按类归并成步骤，类内按 priority 升序、再按 requestId
     *   · 目标不在基线里的请求 → 记进 externalTargets（混入别的模组是合法用法，不能丢）
     *   · 每个模组的 总数 / 通过 / 拒绝 汇总成 ModApproval，jarHash 拿不到时留空
     *   · 指纹按 11 号文档 3.4 节算法计算（游戏版本 + 三家加载器版本 +
     *     模组编号+版本+jar 哈希 + 格式版本），M06-002 修复：不再只摘要
     *     基线类哈希——换模组 / 改版本 / 篡改单子字段都会改变指纹
     *
     * @param baseJar        基线 jar
     * @param gameVersion    游戏版本
     * @param loaderVersions 三家加载器版本，进指纹
     * @param requests       扫描出的转换请求
     * @param modJars        模组 id → jar；可为空，为空时 jarHash 留空
     * @param modVersions    模组 id → 版本；可为空，为空时 version 留空
     * @return 审批单
     * @throws IOException 读取失败
     */
    public static ApprovalPlan build(Path baseJar, String gameVersion,
                                      List<String> loaderVersions,
                                      List<TransformRequest> requests,
                                      Map<String, Path> modJars,
                                      Map<String, String> modVersions) throws IOException {
        Map<String, String> hashes = baselineHashes(baseJar);

        // M06-004：裁决先做依赖传播，后面的归并、汇总、指纹都用传播后的裁决
        List<TransformRequest> decided = applyDependencySkip(requests);

        Map<String, List<TransformRequest>> byClass = new LinkedHashMap<>();
        Map<String, int[]> perMod = new LinkedHashMap<>();
        Map<String, String> loaderOfMod = new LinkedHashMap<>();
        List<String> externalTargets = new ArrayList<>();

        for (TransformRequest request : decided) {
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
            String version = modVersions == null || modVersions.get(modId) == null
                    ? "" : modVersions.get(modId);
            mods.add(new ModApproval(modId, loaderOfMod.get(modId), version, jarHash,
                    total, approved, total - approved));
        }

        // M06-002：指纹在组装完模组汇总后计算，输入与写进审批单的数据
        // 同源——运行期 RuntimeApprovalGate 用同一函数重算比对
        String fingerprint = ApprovalFingerprint.compute(
                gameVersion, loaderVersions, mods, ApprovalFingerprint.PLAN_VERSION);
        return new ApprovalPlan(ApprovalFingerprint.PLAN_VERSION, gameVersion,
                loaderVersions, fingerprint, classes, mods, externalTargets);
    }

    /**
     * 依赖传播（M06-004）
     *
     * 文档依据：11 号文档 3.5 节（裁决 SKIPPED —— 依赖被拒，跳过，记录依赖关系）
     *
     * 规则（从裁决定义出发，不针对具体样本）：
     *   · 依赖指向裁决不是 APPROVED 的请求（被拒 / 无法验证 / 已被跳过）
     *     → 本请求改判 SKIPPED，原因写"依赖 X 被拒（裁决）"
     *   · 依赖编号在请求集合里不存在 → 改判 SKIPPED，原因写"依赖 X 不存在"
     *     （请求引用了一个没人提出的依赖，等于前提不成立，不能按通过处理）
     *   · 依赖环：A 依赖 B、B 依赖 A 时两条都不可能先成立，环上请求
     *     全部改判 SKIPPED，原因写"依赖成环"
     *   · 反复迭代直到不再产生新的 SKIPPED（传递传播），因此
     *     A→B→C 且 C 被拒时，A 与 B 都是 SKIPPED
     *
     * 为什么必须在这里做，而不是留给运行期：
     *   11 号文档 3.4 节的模组汇总（approved / rejected）与指纹都来自裁决；
     *   依赖被拒却仍记成 APPROVED，会让"模组看到的平台信息"是假的（红线 4）
     *
     * @param requests 原始请求
     * @return 裁决传播后的请求列表（顺序不变）
     */
    private static List<TransformRequest> applyDependencySkip(
            List<TransformRequest> requests) {        Map<String, TransformRequest> byId = new LinkedHashMap<>();
        for (TransformRequest request : requests) {
            if (!request.requestId.isEmpty()) {
                byId.put(request.requestId, request);
            }
        }

        List<TransformRequest> result = new ArrayList<>(requests.size());
        for (TransformRequest request : requests) {
            String reason = blockedReason(request, byId);
            if (reason == null) {
                result.add(request);
            } else {
                result.add(copyWithVerdict(request, TransformVerdict.SKIPPED, reason));
            }
        }

        // 传播：新产生的 SKIPPED 会让依赖它的请求也跟着被拒，直到不再变化
        boolean changed = true;
        while (changed) {
            changed = false;
            Map<String, TransformRequest> current = new LinkedHashMap<>();
            for (TransformRequest request : result) {
                if (!request.requestId.isEmpty()) {
                    current.put(request.requestId, request);
                }
            }
            for (int i = 0; i < result.size(); i++) {
                TransformRequest request = result.get(i);
                if (!request.verdict.isAllowed()) {
                    continue;
                }
                String reason = blockedReason(request, current);
                if (reason != null) {
                    result.set(i, copyWithVerdict(request,
                            TransformVerdict.SKIPPED, reason));
                    changed = true;
                }
            }
        }
        return result;
    }

    /**
     * 判断一条请求是否因依赖被阻断
     *
     * @param request 请求
     * @param byId    当前裁决视图（请求编号 → 请求）
     * @return 阻断原因；未被阻断返回 null
     */
    private static String blockedReason(TransformRequest request,
                                        Map<String, TransformRequest> byId) {
        for (String dependency : request.dependencies) {
            TransformRequest target = byId.get(dependency);
            if (target == null) {
                return "依赖 " + dependency + " 不存在";
            }
            if (!target.verdict.isAllowed()) {
                return "依赖 " + dependency + " 被拒（" + target.verdict + "）";
            }
        }
        if (isPartOfDependencyCycle(request, byId)) {
            return "依赖成环";
        }
        return null;
    }

    /**
     * 判断请求是否在依赖环上
     *
     * @param request 起点请求
     * @param byId    当前裁决视图
     * @return 回到自身返回 true
     */
    private static boolean isPartOfDependencyCycle(TransformRequest request,
                                                    Map<String, TransformRequest> byId) {
        List<String> queue = new ArrayList<>(request.dependencies);
        Set<String> visited = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            String id = queue.remove(0);
            if (id.equals(request.requestId)) {
                return true;
            }
            if (!visited.add(id)) {
                continue;
            }
            TransformRequest next = byId.get(id);
            if (next != null) {
                queue.addAll(next.dependencies);
            }
        }
        return false;
    }

    /**
     * 复制请求并替换裁决与原因
     *
     * TransformRequest 是不可变记录，改判只能重建；其余字段逐条保留，
     * 避免"改裁决时把目标或来源丢掉"
     *
     * @param request 原请求
     * @param verdict 新裁决
     * @param reason  新原因
     * @return 新请求
     */
    private static TransformRequest copyWithVerdict(TransformRequest request,
                                                     TransformVerdict verdict,
                                                     String reason) {
        return new TransformRequest(request.requestId, request.modId, request.loader,
                request.kind, request.targetClass, request.targetMember, request.source,
                request.priority, request.payload, request.dependencies, verdict, reason);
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
