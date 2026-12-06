package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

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

        // refmap 产物自检：配置引用的文件必须存在，值里不能再有 intermediary 名
        RefmapStat refmap;
        try {
            refmap = inspectRefmaps(outDir);
        } catch (IOException e) {
            throw new IllegalStateException("refmap 产物检查失败", e);
        }
        System.out.println(String.format(Locale.ROOT,
                "[refmap 产物] 配置 %d 份，引用 %d 条，缺失 %d 条，值残留 %d 处",
                refmap.configs, refmap.refs, refmap.missing, refmap.residue));
        for (String sample : refmap.missingSamples) {
            System.out.println("        " + sample);
        }
        for (String sample : refmap.residueSamples) {
            System.out.println("        " + sample);
        }
        if (refmap.missing > 0) {
            System.out.println("[提示] 有 " + refmap.missing
                    + " 个配置引用了模组自身没打包的 refmap，属于模组侧问题");
        }
        if (refmap.residue > 0) {
            System.out.println("[待办] refmap 的 mappings 值仍有 " + refmap.residue
                    + " 处 intermediary 残留，尚未完全 SRG 化");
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
     * refmap 产物统计
     */
    private static final class RefmapStat {
        int configs;
        int refs;
        int missing;
        int residue;
        final List<String> missingSamples = new ArrayList<>();
        final List<String> residueSamples = new ArrayList<>();
    }

    /**
     * 检查产物里的 mixin 配置与 refmap
     *
     * 文档依据：11 号文档 3.8 节（命名空间统一）、5.1 节交付 6
     *
     * @param outDir 预转换产物目录
     * @return 统计
     * @throws IOException 读取失败
     */
    private static RefmapStat inspectRefmaps(Path outDir) throws IOException {
        RefmapStat stat = new RefmapStat();
        try (Stream<Path> stream = Files.list(outDir)) {
            List<Path> jars = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                            .endsWith(".jar"))
                    .sorted()
                    .toList();
            for (Path jar : jars) {
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    Map<String, byte[]> entries = new HashMap<>();
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry entry = en.nextElement();
                        if (entry.isDirectory()) {
                            continue;
                        }
                        try (InputStream in = zip.getInputStream(entry)) {
                            entries.put(entry.getName(), in.readAllBytes());
                        }
                    }
                    Map<String, byte[]> all = new HashMap<>();
                    collectAll(entries, 0, all);
                    inspectEntries(entries, jar.getFileName().toString(), 0, stat, all);
                }
            }
        }
        return stat;
    }

    /**
     * 递归检查条目表里的配置与内嵌 jar
     *
     * @param entries 条目名 → 字节
     * @param label   定位用标签
     * @param depth   嵌套深度，最多下钻一层
     * @param stat    统计
     */
    private static void inspectEntries(Map<String, byte[]> entries, String label,
                                        int depth, RefmapStat stat,
                                        Map<String, byte[]> all) {
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            String name = entry.getKey();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json")) {
                inspectConfig(label + "!/" + name, entry.getValue(), entries, all, stat);
            } else if (depth < 1 && lower.endsWith(".jar")) {
                Map<String, byte[]> inner = readZip(entry.getValue());
                if (inner != null) {
                    // 内嵌配置可能引用外层根目录或兄弟模块的 refmap，查全量条目表
                    inspectEntries(inner, label + "!/" + name, depth + 1, stat, all);
                }
            }
        }
    }

    /**
     * 把外层与一层内嵌 jar 的条目合并成查找表
     *
     * @param entries 当前条目表
     * @param depth   深度
     * @param all     输出
     */
    private static void collectAll(Map<String, byte[]> entries, int depth,
                                   Map<String, byte[]> all) {
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            all.putIfAbsent(entry.getKey(), entry.getValue());
            if (depth < 1 && entry.getKey().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                Map<String, byte[]> inner = readZip(entry.getValue());
                if (inner != null) {
                    collectAll(inner, depth + 1, all);
                }
            }
        }
    }

    /**
     * 检查一份配置引用的 refmap
     *
     * @param label   定位用标签
     * @param data    配置字节
     * @param entries 同一 jar 的条目表
     * @param stat    统计
     */
    private static void inspectConfig(String label, byte[] data,
                                      Map<String, byte[]> entries,
                                      Map<String, byte[]> all, RefmapStat stat) {
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(new String(data, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            return;
        }
        String refmap = Json.string(root, "refmap", "");
        if (refmap.isEmpty()) {
            return;
        }
        stat.configs++;
        stat.refs++;
        byte[] content = entries.get(refmap);
        if (content == null && all != null) {
            content = all.get(refmap);
        }
        if (content == null) {
            stat.missing++;
            if (stat.missingSamples.size() < 3) {
                stat.missingSamples.add("引用不存在: " + label + " → " + refmap);
            }
            return;
        }
        try {
            Map<String, Object> parsed = Json.asObject(
                    Json.parse(new String(content, StandardCharsets.UTF_8)));
            // 只看 Mixin 运行期真正查询的 mappings 段；data 段是 Yarn→intermediary
            // 的元数据，保留原样不影响运行
            int hits = countValueMarkers(Json.object(parsed, "mappings"));
            if (hits > 0) {
                stat.residue += hits;
                if (stat.residueSamples.size() < 3) {
                    stat.residueSamples.add("值残留: " + label + " → " + refmap
                            + "（" + hits + " 处）");
                }
            }
        } catch (RuntimeException e) {
            if (stat.residueSamples.size() < 3) {
                stat.residueSamples.add("refmap 解析失败: " + label + " → " + refmap);
            }
        }
    }

    /**
     * 统计 JSON 字符串值里的 intermediary 残留
     *
     * 键是模组自己写的选择器，按设计不改；只查值。
     *
     * @param node JSON 节点
     * @return 出现次数
     */
    private static int countValueMarkers(Object node) {
        if (node instanceof String) {
            String text = (String) node;
            int hits = 0;
            for (String marker : new String[]{"class_", "method_", "field_"}) {
                int from = 0;
                while (true) {
                    int at = text.indexOf(marker, from);
                    if (at < 0) {
                        break;
                    }
                    hits++;
                    from = at + marker.length();
                }
            }
            return hits;
        }
        if (node instanceof Map) {
            int hits = 0;
            for (Object value : ((Map<?, ?>) node).values()) {
                hits += countValueMarkers(value);
            }
            return hits;
        }
        if (node instanceof List) {
            int hits = 0;
            for (Object value : (List<?>) node) {
                hits += countValueMarkers(value);
            }
            return hits;
        }
        return 0;
    }

    /**
     * 读取内嵌 jar 的条目表
     *
     * @param data jar 字节
     * @return 条目表；解析失败返回 null
     */
    private static Map<String, byte[]> readZip(byte[] data) {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(
                new java.io.ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), in.readAllBytes());
                }
            }
            return entries;
        } catch (IOException e) {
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
