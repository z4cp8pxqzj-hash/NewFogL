package com.newfogl.loader.bootstrap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * NestedModDiscoverySelfTest - 通用清单与内嵌模组发现的离线自检
 *
 * 文档依据：Fabric 的 jar-in-jar 规范、Forge / NeoForge 的 jarjar 约定、
 *           11 号文档 3.3 节（请求来源）
 *
 * 职责：
 *   · 真实样本：统计发现到的模组、内嵌模组与重复项
 *   · 合成样本：通用 jar（三套清单）按房间选清单；内嵌 jar 里的模组被纳入；
 *     同 modId 只保留先出现的
 *
 * 不负责：
 *   · 实例化入口（需要真实类加载器与加载器 API）
 *   · 真实启动
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.bootstrap.NestedModDiscoverySelfTest &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部断言通过
 *   · 合成 jar 写在临时目录，跑完删除
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NestedModDiscoverySelfTest {

    private static int passed;
    private static int failed;

    private NestedModDiscoverySelfTest() {
    }

    public static void main(String[] args) throws Exception {
        List<Path> jars = new ArrayList<>();
        for (String arg : args) {
            Path jar = Path.of(arg);
            if (Files.isRegularFile(jar)) {
                jars.add(jar);
            }
        }
        if (jars.isEmpty()) {
            System.out.println("用法: NestedModDiscoverySelfTest <模组 jar...>");
            System.exit(1);
        }

        ModDiscovery.ScanResult real = ModDiscovery.scanDetailed(jars, "fabric");
        int nestedLabels = 0;
        for (ModDiscovery.DiscoveredMod mod : real.mods) {
            if (mod.jarName.contains("!/")) {
                nestedLabels++;
            }
        }
        System.out.println(String.format(Locale.ROOT,
                "[规模] jar %d 个：发现模组 %d（其中内嵌保留 %d），内嵌 jar %d 个，"
                        + "内嵌重复跳过 %d 个（总跳过 %d）",
                jars.size(), real.mods.size(), nestedLabels, real.nestedJars,
                real.nestedSkipped, real.duplicates));
        for (String sample : real.samples) {
            System.out.println("        " + sample);
        }

        check("真实样本发现到内嵌 jar", real.nestedJars > 0);
        check("真实样本发现到内嵌模组", real.nestedMods > 0);
        check("内嵌模组标签带 !/", nestedLabels == real.nestedMods);

        Path dir = Files.createTempDirectory("newfog-discovery-");
        try {
            syntheticChecks(dir);
        } finally {
            deleteTree(dir);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 合成样本断言
     *
     * @param dir 临时目录
     * @throws IOException 写入失败
     */
    private static void syntheticChecks(Path dir) throws IOException {
        // 1. 通用 jar：三套清单
        Map<String, byte[]> universal = new LinkedHashMap<>();
        universal.put("fabric.mod.json", utf8("{\"id\":\"universal-fabric\","
                + "\"version\":\"1.0\",\"entrypoints\":{\"main\":[\"a.B\"]}}"));
        universal.put("META-INF/mods.toml", utf8("modLoader=\"javafml\"\n"
                + "[[mods]]\nmodId=\"universal-forge\"\n"));
        universal.put("META-INF/neoforge.mods.toml", utf8("modLoader=\"javafml\"\n"
                + "[[mods]]\nmodId=\"universal-neo\"\n"));
        Path universalJar = dir.resolve("universal.jar");
        Files.write(universalJar, buildJar(universal));

        check("fabric 房间走 fabric 清单",
                "universal-fabric".equals(firstId(universalJar, "fabric")));
        check("forge 房间走 mods.toml",
                "universal-forge".equals(firstId(universalJar, "forge")));
        check("neoforge 房间走 neoforge.mods.toml",
                "universal-neo".equals(firstId(universalJar, "neoforge")));

        // 2. 外层 + 内嵌：内嵌模组要被发现，入口分组要保留
        Map<String, byte[]> child = new LinkedHashMap<>();
        child.put("fabric.mod.json", utf8("{\"id\":\"child\",\"version\":\"2.0\","
                + "\"entrypoints\":{\"client\":[\"c.Client\"]}}"));
        Map<String, byte[]> outer = new LinkedHashMap<>();
        outer.put("fabric.mod.json", utf8("{\"id\":\"outer\",\"version\":\"1.0\","
                + "\"entrypoints\":{\"main\":[\"o.Main\"]}}"));
        outer.put("META-INF/jars/child.jar", buildJar(child));
        Path outerJar = dir.resolve("outer.jar");
        Files.write(outerJar, buildJar(outer));

        ModDiscovery.ScanResult nested = ModDiscovery.scanDetailed(
                List.of(outerJar), "fabric");
        ModDiscovery.DiscoveredMod childMod = byId(nested.mods, "child");
        check("内嵌模组被发现", childMod != null);
        check("内嵌模组标签带外层与内嵌路径",
                childMod != null && childMod.jarName.contains("!/META-INF/jars/child.jar"));
        check("内嵌模组入口被解析", childMod != null && childMod.entrypoints.size() == 1
                && "client".equals(childMod.entrypoints.get(0).type)
                && "c.Client".equals(childMod.entrypoints.get(0).className));

        // 3. 跨 jar 同 id：先扫描到的优先，后扫描到的内嵌被跳过
        Map<String, byte[]> slim = new LinkedHashMap<>();
        slim.put("fabric.mod.json", utf8("{\"id\":\"dup\",\"version\":\"1.0\"}"));
        Path slimJar = dir.resolve("dup-top.jar");
        Files.write(slimJar, buildJar(slim));

        Map<String, byte[]> dupChild = new LinkedHashMap<>();
        dupChild.put("fabric.mod.json", utf8("{\"id\":\"dup\",\"version\":\"2.0\"}"));
        Map<String, byte[]> dupOuter = new LinkedHashMap<>();
        dupOuter.put("fabric.mod.json", utf8("{\"id\":\"carrier\",\"version\":\"1.0\"}"));
        dupOuter.put("META-INF/jars/dup.jar", buildJar(dupChild));
        Path dupJar = dir.resolve("carrier.jar");
        Files.write(dupJar, buildJar(dupOuter));

        ModDiscovery.ScanResult dup = ModDiscovery.scanDetailed(
                List.of(slimJar, dupJar), "fabric");
        int dupCount = 0;
        for (ModDiscovery.DiscoveredMod mod : dup.mods) {
            if ("dup".equals(mod.modId)) {
                dupCount++;
            }
        }
        check("同 id 只保留一个", dupCount == 1);
        check("同 id 的内嵌模组被跳过", dup.nestedSkipped == 1 && dup.duplicates == 1);
        check("同 id 保留先扫描到的", byId(dup.mods, "dup") != null
                && !byId(dup.mods, "dup").jarName.contains("!/"));

        // 4. 两个内嵌同 id：保留高版本
        Map<String, byte[]> lowChild = new LinkedHashMap<>();
        lowChild.put("fabric.mod.json", utf8("{\"id\":\"ver\",\"version\":\"1.0\"}"));
        Map<String, byte[]> lowCarrier = new LinkedHashMap<>();
        lowCarrier.put("fabric.mod.json", utf8("{\"id\":\"carrier-a\",\"version\":\"1.0\"}"));
        lowCarrier.put("META-INF/jars/ver.jar", buildJar(lowChild));
        Path lowJar = dir.resolve("carrier-a.jar");
        Files.write(lowJar, buildJar(lowCarrier));

        Map<String, byte[]> highChild = new LinkedHashMap<>();
        highChild.put("fabric.mod.json", utf8("{\"id\":\"ver\",\"version\":\"2.0\"}"));
        Map<String, byte[]> highCarrier = new LinkedHashMap<>();
        highCarrier.put("fabric.mod.json", utf8("{\"id\":\"carrier-b\",\"version\":\"1.0\"}"));
        highCarrier.put("META-INF/jars/ver.jar", buildJar(highChild));
        Path highJar = dir.resolve("carrier-b.jar");
        Files.write(highJar, buildJar(highCarrier));

        ModDiscovery.ScanResult versions = ModDiscovery.scanDetailed(
                List.of(lowJar, highJar), "fabric");
        check("两个内嵌同 id 保留高版本", byId(versions.mods, "ver") != null
                && "2.0".equals(byId(versions.mods, "ver").version)
                && versions.duplicates == 1);
    }

    /**
     * 取扫描结果里第一条模组的 id
     *
     * @param jar     模组 jar
     * @param roomKey 房间键
     * @return id；没有返回空串
     */
    private static String firstId(Path jar, String roomKey) {
        List<ModDiscovery.DiscoveredMod> mods = ModDiscovery.scan(List.of(jar), roomKey);
        return mods.isEmpty() || mods.get(0).modId == null ? "" : mods.get(0).modId;
    }

    /**
     * 按 id 找模组
     *
     * @param mods 模组列表
     * @param id   modId
     * @return 模组；没有返回 null
     */
    private static ModDiscovery.DiscoveredMod byId(List<ModDiscovery.DiscoveredMod> mods,
                                                  String id) {
        for (ModDiscovery.DiscoveredMod mod : mods) {
            if (id.equals(mod.modId)) {
                return mod;
            }
        }
        return null;
    }

    /**
     * 文本转 UTF-8 字节
     *
     * @param text 文本
     * @return 字节
     */
    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 打一个内存 jar
     *
     * @param entries 条目表
     * @return jar 字节
     * @throws IOException 写入失败
     */
    private static byte[] buildJar(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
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
