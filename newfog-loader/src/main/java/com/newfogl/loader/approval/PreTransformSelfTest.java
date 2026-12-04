package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * PreTransformSelfTest - 预转换的离线自检
 *
 * 文档依据：11 号文档 3.5 节（可选预转换）、3.8 节（命名空间统一）
 *
 * 职责：
 *   · 用真实的 Fabric 模组 jar 跑一遍预转换，打印可核对的数字
 *   · 断言产物里不残留 intermediary 名字（class_ / method_ 前缀）
 *   · 打印 refmap 与 accesswidener 的改写条数和未解析条数
 *
 * 不负责：
 *   · 启动游戏
 *   · 改写基线原版类（accesswidener 作用于 MC 的那一半属于后续步骤）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.PreTransformSelfTest \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;输出目录&gt; &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部通过，1 表示有失败项
 *   · 残留计数只针对 class 常量池原文里出现的 intermediary 名字，
 *     这类引用多是反射用的字符串，改写器覆盖不到，应当为 0 或能逐条解释
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class PreTransformSelfTest {

    private static int passed;
    private static int failed;

    private PreTransformSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            System.out.println("用法: PreTransformSelfTest "
                    + "<intermediary jar> <libraries 目录> <输出目录> <模组 jar...>");
            System.exit(1);
        }

        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path outDir = Path.of(args[2]);

        IntermediaryToOfficialMappings chain;
        try {
            long startedAt = System.nanoTime();
            chain = IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println("[规模] 映射链: 类 " + chain.classCount()
                    + " / 字段 " + chain.fieldCount()
                    + " / 方法 " + chain.methodCount()
                    + "，耗时 " + millis + " ms");
            check("[签名表] 字段签名 " + chain.fieldSrgBySignature().size()
                            + " 条，方法签名 " + chain.methodSrgBySignature().size() + " 条",
                    !chain.fieldSrgBySignature().isEmpty()
                            && !chain.methodSrgBySignature().isEmpty());
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 映射链载入失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        Map<String, ClassHierarchy.Node> hierarchy = findHierarchy(librariesDir);
        NamespaceMapper mapper = new NamespaceMapper(chain, hierarchy);
        NewFogClassRemapper remapper = new NewFogClassRemapper(chain);

        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            System.out.println("[失败] 输出目录创建失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        PreTransformer.Stats total = new PreTransformer.Stats();
        int jars = 0;

        for (int i = 3; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (!Files.isRegularFile(jar)) {
                check("模组不存在: " + jar, false);
                continue;
            }
            try {
                PreTransformer.Stats one = PreTransformer.transformJar(
                        jar, outDir.resolve(jar.getFileName().toString()),
                        remapper, mapper);
                total.add(one);
                jars++;
            } catch (IOException | RuntimeException e) {
                check("转换失败: " + jar.getFileName() + "，" + e.getMessage(), false);
            }
        }

        System.out.println(String.format(Locale.ROOT,
                "[结果] jar %d 个，class %d 个；改名 %d 个类 / %d 处名字",
                jars, total.classes, remapper.remappedClasses(), remapper.remappedNames()));

        System.out.println(String.format(Locale.ROOT,
                "[内嵌] jar %d 个，类 %d 个，读取失败 %d 个，清单读不出 %d 个",
                total.nestedJars, total.nestedClasses, total.nestedFailed,
                total.manifestUnread));

        System.out.println(String.format(Locale.ROOT,
                "[refmap] 改写 %d 条，未解析 %d 条",
                total.refmapRewritten, total.refmapUnresolved));

        System.out.println(String.format(Locale.ROOT,
                "[accesswidener] 直接命中 %d 行，父链回退 %d 行，签名兜底 %d 行，未解析 %d 行",
                total.awRewritten, total.awInherited, total.awSignature, total.awUnresolved));

        printSamples("refmap 未解析", total.refmapSamples);
        printSamples("accesswidener 未解析", total.awSamples);
        printSamples("accesswidener 回退命中", total.awInheritedSamples);
        printSamples("类引用残留", total.residueSamples);
        printSamples("内嵌 jar 失败", total.nestedSamples);
        printSamples("内嵌清单读取失败", total.manifestSamples);

        System.out.println(String.format(Locale.ROOT,
                "[残留] 类引用 %d 处（硬失败），字符串常量 %d 处（需映射服务替换）",
                total.residues, total.stringResidues));

        check("类引用残留 intermediary 名字 " + total.residues + " 处",
                total.residues == 0);
        check("内嵌 jar 读取失败 " + total.nestedFailed + " 个",
                total.nestedFailed == 0);
        check("内嵌清单读取失败 " + total.manifestUnread + " 个",
                total.manifestUnread == 0);
        if (total.nestedJars > 0) {
            check("内嵌 jar 被递归转换（" + total.nestedJars + " 个 / "
                    + total.nestedClasses + " 类）", total.nestedClasses > 0);
        } else {
            System.out.println("[提示] 输入里没有内嵌 jar，跳过递归转换断言");
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 从 libraries 里找 srg jar 并建类层级
     *
     * 找不到或解析失败时返回 null，AW 的父链回退自动关闭（与未装 Forge 时一致）。
     *
     * @param librariesDir libraries 目录
     * @return 层级表，可为空
     */
    private static Map<String, ClassHierarchy.Node> findHierarchy(Path librariesDir) {
        Path root = librariesDir.resolve("net").resolve("minecraft").resolve("client");
        if (!Files.isDirectory(root)) {
            System.out.println("[警告] 找不到 client 目录，AW 不做父链回退");
            return null;
        }
        Path srgJar;
        try (Stream<Path> stream = Files.walk(root, 3)) {
            srgJar = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith("-srg.jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            System.out.println("[警告] 查找 srg jar 失败，AW 不做父链回退: " + e.getMessage());
            return null;
        }
        if (srgJar == null) {
            System.out.println("[警告] 找不到 srg jar，AW 不做父链回退");
            return null;
        }
        try {
            long startedAt = System.nanoTime();
            Map<String, ClassHierarchy.Node> table = ClassHierarchy.load(srgJar);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println("[规模] 类层级 " + table.size() + " 个类，耗时 " + millis + " ms（"
                    + srgJar.getFileName() + "）");
            return table;
        } catch (IOException | RuntimeException e) {
            System.out.println("[警告] 类层级载入失败，AW 不做父链回退: " + e.getMessage());
            return null;
        }
    }

    /**
     * 打印一组样例
     *
     * @param label   标题
     * @param samples 样例列表
     */
    private static void printSamples(String label, java.util.List<String> samples) {
        if (samples.isEmpty()) {
            return;
        }
        System.out.println(label + " 样例（最多 5 条）:");
        for (int i = 0; i < Math.min(5, samples.size()); i++) {
            System.out.println("        " + samples.get(i));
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
