package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * TransformScannerSelfTest - Mixin 配置扫描的离线自检
 *
 * 文档依据：11 号文档 3.3 节（转换请求）、5.1 节交付 4（TransformScanner）
 *
 * 职责：
 *   · 用真实模组跑一遍扫描，打印配置、混入类、目标的分布
 *   · 校验内部一致性：目标数与请求数相等、三项裁决之和等于目标数、非通过项都有原因
 *   · 独立复核：通过的请求，其目标类必须能在基线或模组 jar 里找到
 *   · 复现性：同一输入跑两次，请求编号与裁决必须完全一致
 *
 * 不负责：
 *   · 注入点试用（需要 ASM 与 Mixin 运行时，属于 S5）
 *   · 启动游戏
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.TransformScannerSelfTest \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;srg jar&gt; &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部断言通过，1 表示有失败项
 *   · 分布比只给绿灯重要：拒绝原因按类别计数并给样例
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class TransformScannerSelfTest {

    private static int passed;
    private static int failed;

    private TransformScannerSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            System.out.println("用法: TransformScannerSelfTest "
                    + "<intermediary jar> <libraries 目录> <srg jar> <模组 jar...>");
            System.exit(1);
        }

        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);

        List<Path> jars = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (!java.nio.file.Files.isRegularFile(jar)) {
                System.out.println("[跳过] 不存在: " + jar);
                continue;
            }
            jars.add(jar);
        }

        IntermediaryToOfficialMappings chain;
        Map<String, ClassHierarchy.Node> base;
        try {
            long startedAt = System.nanoTime();
            chain = IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
            base = ClassHierarchy.load(srgJar);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println(String.format(Locale.ROOT,
                    "[输入] 映射链 类 %d / 字段 %d / 方法 %d，类层级 %d 个类，载入 %d ms",
                    chain.classCount(), chain.fieldCount(), chain.methodCount(),
                    base.size(), millis));
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 输入载入失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        TransformScanner.Result first = TransformScanner.scan(jars, "fabric", chain, base);
        TransformScanner.Stats stats = first.stats;

        System.out.println(String.format(Locale.ROOT,
                "[规模] jar %d 个（内嵌 jar %d 个、内嵌类 %d 个），含配置的模组 %d 个"
                        + "（其中 %d 个未产生请求），配置 %d 份"
                        + "（清单声明 %d / 文件名 %d / toml %d / MANIFEST %d），解析失败 %d",
                stats.jars, stats.nestedJars, stats.nestedClasses,
                stats.modsWithConfigs, stats.modsWithoutRequests, stats.configs,
                stats.sourceFabric, stats.sourceFile, stats.sourceToml,
                stats.sourceManifest, stats.configsUnparsed));
        System.out.println(String.format(Locale.ROOT,
                "[混入类] 共 %d：有注解 %d，缺注解 %d，类文件缺失 %d，无目标 %d；"
                        + "服务端专用跳过 %d",
                stats.mixinClasses, stats.annotatedClasses, stats.classesWithoutAnnotation,
                stats.classesMissing, stats.classesWithoutTarget, stats.serverSkipped));
        System.out.println(String.format(Locale.ROOT,
                "[目标] 共 %d：通过 %d，拒绝 %d，无法验证 %d",
                stats.targets, stats.approved, stats.rejected, stats.unverified));

        if (!stats.rejectedReasons.isEmpty()) {
            System.out.println("[拒绝原因]");
            for (Map.Entry<String, Integer> entry : stats.rejectedReasons.entrySet()) {
                System.out.println("        " + entry.getKey() + " " + entry.getValue());
            }
        }
        if (!stats.samples.isEmpty()) {
            System.out.println("[样例]（最多 " + stats.samples.size() + " 条）");
            for (String sample : stats.samples) {
                System.out.println("        " + sample);
            }
        }

        check("目标数与请求数一致",
                stats.targets == first.requests.size());
        check("三项裁决之和等于目标数",
                stats.approved + stats.rejected + stats.unverified == stats.targets);
        check("非通过请求都有原因", allRejectedHaveReason(first.requests));

        Set<String> modClasses = collectModClasses(jars);
        check("通过的请求都能定位到基线或模组集合",
                approvedTargetsExist(first.requests, base, modClasses));

        TransformScanner.Result second = TransformScanner.scan(jars, "fabric", chain, base);
        check("两次扫描结果一致（编号与裁决）", sameOutcome(first.requests, second.requests));

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 非通过请求必须有原因
     *
     * @param requests 请求列表
     * @return 全部有原因返回 true
     */
    private static boolean allRejectedHaveReason(List<TransformRequest> requests) {
        for (TransformRequest request : requests) {
            if (!request.verdict.isAllowed() && request.reason.isEmpty()) {
                System.out.println("        缺少原因: " + request.requestId);
                return false;
            }
        }
        return true;
    }

    /**
     * 通过的请求，目标类必须能在基线或模组 jar 里找到
     *
     * 独立于 TransformScanner 的判定逻辑重新核对，避免"自己验证自己"。
     *
     * @param requests   请求列表
     * @param base       基线层级
     * @param modClasses 模组 jar 提供的类名
     * @return 全部可定位返回 true
     */
    private static boolean approvedTargetsExist(List<TransformRequest> requests,
                                                Map<String, ClassHierarchy.Node> base,
                                                Set<String> modClasses) {
        for (TransformRequest request : requests) {
            if (!request.verdict.isAllowed()) {
                continue;
            }
            if (!base.containsKey(request.targetClass)
                    && !modClasses.contains(request.targetClass)) {
                System.out.println("        目标不存在: " + request.requestId
                        + " → " + request.targetClass);
                return false;
            }
        }
        return true;
    }

    /**
     * 比较两次扫描的编号与裁决
     *
     * @param first  第一次
     * @param second 第二次
     * @return 完全一致返回 true
     */
    private static boolean sameOutcome(List<TransformRequest> first,
                                       List<TransformRequest> second) {
        if (first.size() != second.size()) {
            System.out.println("        请求数不同: " + first.size() + " / " + second.size());
            return false;
        }
        for (int i = 0; i < first.size(); i++) {
            TransformRequest a = first.get(i);
            TransformRequest b = second.get(i);
            if (!a.requestId.equals(b.requestId) || a.verdict != b.verdict
                    || !a.targetClass.equals(b.targetClass)) {
                System.out.println("        第 " + i + " 条不一致: "
                        + a.requestId + " / " + b.requestId);
                return false;
            }
        }
        return true;
    }

    /**
     * 收集模组 jar 里的类名
     *
     * @param jars 模组 jar
     * @return 类内部名集合
     */
    private static Set<String> collectModClasses(List<Path> jars) {
        Set<String> classes = new HashSet<>();
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.endsWith(".class")) {
                        classes.add(name.substring(0, name.length() - ".class".length()));
                    }
                }
                for (com.newfogl.loader.jij.NestedJars.NestedJar nested
                        : com.newfogl.loader.jij.NestedJars.load(zip).jars) {
                    for (String name : nested.entries.keySet()) {
                        if (name.endsWith(".class")) {
                            classes.add(name.substring(0, name.length() - ".class".length()));
                        }
                    }
                }
            } catch (IOException e) {
                // 读不到的 jar 已在上层跳过
            }
        }
        return classes;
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
