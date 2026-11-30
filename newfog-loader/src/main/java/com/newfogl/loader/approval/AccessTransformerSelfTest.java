package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * AccessTransformerSelfTest - 基线访问转换的离线自检
 *
 * 文档依据：11 号文档 3.3 节（ACCESS_TRANSFORMER）、3.5 节（可选预转换）
 *
 * 职责：
 *   · 用真实模组的 accesswidener 给 srg 基座打访问补丁
 *   · 打印规则条数、应用条数、未命中条数与样例
 *   · 断言输入输出类数一致（补丁不应增删类）
 *
 * 不负责：
 *   · 启动游戏
 *   · 校验运行期是否真的访问成功
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.AccessTransformerSelfTest \
 *        &lt;libraries 目录&gt; &lt;intermediary jar&gt; &lt;srg jar&gt; &lt;输出 jar&gt; &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示类数一致且至少应用了一条规则
 *   · 未命中必须打出来：它们对应映射缺口的真实位置
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class AccessTransformerSelfTest {

    private static int passed;
    private static int failed;

    private AccessTransformerSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 5) {
            System.out.println("用法: AccessTransformerSelfTest "
                    + "<libraries 目录> <intermediary jar> <srg jar> <输出 jar> <模组 jar...>");
            System.exit(1);
        }

        Path librariesDir = Path.of(args[0]);
        Path intermediaryJar = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);
        Path outJar = Path.of(args[3]);

        IntermediaryToOfficialMappings chain;
        try {
            chain = IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 映射链载入失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        Map<String, ClassHierarchy.Node> hierarchy = null;
        try {
            long startedAt = System.nanoTime();
            hierarchy = ClassHierarchy.load(srgJar);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println("[规模] 类层级 " + hierarchy.size() + " 个类，耗时 " + millis + " ms");
        } catch (IOException | RuntimeException e) {
            System.out.println("[警告] 类层级载入失败，AW 不做父链回退: " + e.getMessage());
        }

        NamespaceMapper mapper = new NamespaceMapper(chain, hierarchy);
        List<String> awTexts = new ArrayList<>();
        int awFiles = 0;
        int awDirect = 0;
        int awInherited = 0;
        int awSignature = 0;
        int awUnresolved = 0;
        List<String> inheritedSamples = new ArrayList<>();

        for (int i = 4; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (!Files.isRegularFile(jar)) {
                check("模组不存在: " + jar, false);
                continue;
            }
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory() || !entry.getName().endsWith(".accesswidener")) {
                        continue;
                    }
                    String raw;
                    try (InputStream in = zip.getInputStream(entry)) {
                        raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                    int[] stat = new int[4];
                    awTexts.add(mapper.rewriteAccessWidener(raw, stat, null, inheritedSamples));
                    awDirect += stat[0];
                    awInherited += stat[2];
                    awSignature += stat[3];
                    awUnresolved += stat[1];
                    awFiles++;
                }
            } catch (IOException e) {
                check("读取失败: " + jar.getFileName() + "，" + e.getMessage(), false);
            }
        }

        System.out.println("[输入] accesswidener 文件 " + awFiles + " 个");
        System.out.println("[AW] 直接命中 " + awDirect + " 行，父链回退 " + awInherited
                + " 行，签名兜底 " + awSignature + " 行，未解析 " + awUnresolved + " 行");
        for (String sample : inheritedSamples) {
            System.out.println("        " + sample);
        }

        AccessTransformer.Stats stats;
        try {
            long startedAt = System.nanoTime();
            stats = AccessTransformer.apply(srgJar, outJar, awTexts);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println(String.format(Locale.ROOT,
                    "[规模] 规则 %d 条，应用 %d，未命中 %d；类 %d → %d，变动 %d 个类，耗时 %d ms",
                    stats.rules, stats.applied, stats.missed,
                    stats.classesIn, stats.classesOut, stats.classesChanged, millis));
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 访问转换失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        if (!stats.missedSamples.isEmpty()) {
            System.out.println("[未命中] 样例（最多 5 条）:");
            for (int i = 0; i < Math.min(5, stats.missedSamples.size()); i++) {
                System.out.println("        " + stats.missedSamples.get(i));
            }
        }

        check("规则数大于 0", stats.rules > 0);
        check("至少应用一条", stats.applied > 0);
        check("类数一致（" + stats.classesIn + " → " + stats.classesOut + "）",
                stats.classesIn == stats.classesOut);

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
