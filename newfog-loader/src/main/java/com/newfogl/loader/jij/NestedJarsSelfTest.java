package com.newfogl.loader.jij;

import com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader;
import com.newfogl.loader.sandbox.NewFogSharedClassLoader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * NestedJarsSelfTest - jar-in-jar 的离线自检
 *
 * 文档依据：Fabric 的 jar-in-jar 规范、11 号文档 3.3 节
 *
 * 职责：
 *   · 统计真实模组里的内嵌 jar、类与去重情况
 *   · 验证环境加载器：内嵌类可加载、内嵌资源可读、外层资源优先
 *   · 用临时构造的 jar 验证规范断言：外层优先、同 id 保留高版本
 *
 * 不负责：
 *   · 内嵌模组的入口初始化（当前未实现）
 *   · 真实游戏启动
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.jij.NestedJarsSelfTest &lt;srg jar&gt; &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部断言通过
 *   · 真实样本只用于"能加载"的冒烟；优先级与去重由临时 jar 按规范断言
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NestedJarsSelfTest {

    private static int passed;
    private static int failed;

    private NestedJarsSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("用法: NestedJarsSelfTest <srg jar> <模组 jar...>");
            System.exit(1);
        }

        Path srgJar = Path.of(args[0]);
        List<Path> jars = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (Files.isRegularFile(jar)) {
                jars.add(jar);
            }
        }

        // 1. 真实样本：统计与可加载性
        int nestedJars = 0;
        int nestedClasses = 0;
        int duplicates = 0;
        List<String> samples = new ArrayList<>();
        Set<String> topClasses = new HashSet<>();
        Set<String> topEntries = new HashSet<>();
        Map<String, byte[]> nestedEntries = new LinkedHashMap<>();

        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                zip.stream().filter(e -> !e.isDirectory()).forEach(e -> topEntries.add(e.getName()));
                for (ZipEntry entry : java.util.Collections.list(zip.entries())) {
                    if (entry.getName().endsWith(".class")) {
                        topClasses.add(stripClass(entry.getName()));
                    }
                }
                NestedJars.Result result = NestedJars.load(zip);
                nestedJars += result.jars.size();
                nestedClasses += result.classCount();
                duplicates += result.duplicates;
                for (String sample : result.samples) {
                    if (samples.size() < 5) {
                        samples.add(sample);
                    }
                }
                for (NestedJars.NestedJar nested : result.jars) {
                    for (Map.Entry<String, byte[]> entry : nested.entries.entrySet()) {
                        nestedEntries.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            } catch (IOException e) {
                System.out.println("[跳过] " + jar.getFileName() + ": " + e.getMessage());
            }
        }

        System.out.println(String.format(Locale.ROOT,
                "[规模] 真实 jar %d 个：内嵌 jar %d 个，内嵌类 %d 个，去重丢弃 %d 个",
                jars.size(), nestedJars, nestedClasses, duplicates));
        for (String sample : samples) {
            System.out.println("        去重: " + sample);
        }

        URL[] urls = new URL[jars.size()];
        for (int i = 0; i < jars.size(); i++) {
            urls[i] = jars.get(i).toUri().toURL();
        }
        NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                "selftest-shared", new URL[]{srgJar.toUri().toURL()},
                ClassLoader.getSystemClassLoader());
        NewFogEnvironmentClassLoader env = new NewFogEnvironmentClassLoader(
                "selftest-env", urls, shared, null);

        System.out.println("[加载器] " + env.nestedSummary());

        // 内嵌类可加载：挑一个只在内嵌 jar 里出现的类
        String nestedOnlyClass = null;
        String nestedOnlyFallback = null;
        for (String name : nestedEntries.keySet()) {
            if (!name.endsWith(".class")) {
                continue;
            }
            String className = stripClass(name);
            if (topClasses.contains(className)
                    || className.endsWith("module-info")
                    || className.startsWith("net/minecraft/")) {
                continue;
            }
            if (className.endsWith("package-info")) {
                if (nestedOnlyFallback == null) {
                    nestedOnlyFallback = className;
                }
                continue;
            }
            nestedOnlyClass = className;
            break;
        }
        if (nestedOnlyClass == null) {
            nestedOnlyClass = nestedOnlyFallback;
        }
        if (nestedOnlyClass == null) {
            System.out.println("[提示] 没有只出现在内嵌 jar 里的类，跳过类加载检查");
        } else {
            Class<?> loaded = env.loadClass(nestedOnlyClass.replace('/', '.'));
            check("内嵌类由环境加载器定义: " + loaded.getName(),
                    loaded.getClassLoader() == env);
        }

        // 内嵌资源可读：挑一个只在内嵌 jar 里出现的资源
        String nestedOnlyResource = null;
        for (String name : nestedEntries.keySet()) {
            if (!name.endsWith(".class") && !name.endsWith("/") && !topEntries.contains(name)) {
                nestedOnlyResource = name;
                break;
            }
        }
        if (nestedOnlyResource == null) {
            System.out.println("[提示] 没有只出现在内嵌 jar 里的资源，跳过资源检查");
        } else {
            try (InputStream in = env.getResourceAsStream(nestedOnlyResource)) {
                check("内嵌资源可读: " + nestedOnlyResource, in != null);
            }
        }

        // 外层资源优先：fabric.mod.json 同时存在于外层与内嵌 jar
        byte[] topFabricJson = null;
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                ZipEntry entry = zip.getEntry("fabric.mod.json");
                if (entry != null) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        topFabricJson = in.readAllBytes();
                    }
                }
            }
            if (topFabricJson != null) {
                break;
            }
        }
        if (topFabricJson != null) {
            try (InputStream in = env.getResourceAsStream("fabric.mod.json")) {
                byte[] actual = in == null ? null : in.readAllBytes();
                check("外层资源优先于内嵌 jar", actual != null
                        && new String(actual, StandardCharsets.UTF_8)
                        .equals(new String(topFabricJson, StandardCharsets.UTF_8)));
            }
        }

        // 共享父仍然唯一提供原版类
        Class<?> vanilla = env.loadClass("net.minecraft.client.main.Main");
        check("原版类仍由共享父提供", vanilla.getClassLoader() == shared);

        // 2. 临时 jar：按规范断言外层优先与同 id 高版本保留
        syntheticChecks();

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 构造临时 jar，断言两条规范
     *
     * @throws Exception 读写失败
     */
    private static void syntheticChecks() throws Exception {
        Path dir = Files.createTempDirectory("newfog-jij-");
        try {
            Map<String, byte[]> inner = new LinkedHashMap<>();
            inner.put("probe.txt", "nested".getBytes(StandardCharsets.UTF_8));
            inner.put("probe2.txt", "nested-only".getBytes(StandardCharsets.UTF_8));

            Map<String, byte[]> dup1 = new LinkedHashMap<>();
            dup1.put("fabric.mod.json",
                    "{\"id\":\"dup\",\"version\":\"1.0\"}".getBytes(StandardCharsets.UTF_8));
            Map<String, byte[]> dup2 = new LinkedHashMap<>();
            dup2.put("fabric.mod.json",
                    "{\"id\":\"dup\",\"version\":\"2.0\"}".getBytes(StandardCharsets.UTF_8));

            Map<String, byte[]> outer = new LinkedHashMap<>();
            outer.put("probe.txt", "top".getBytes(StandardCharsets.UTF_8));
            outer.put("META-INF/jars/inner.jar", buildJar(inner));
            outer.put("META-INF/jars/dup1.jar", buildJar(dup1));
            outer.put("META-INF/jars/dup2.jar", buildJar(dup2));
            Path outerJar = dir.resolve("outer.jar");
            Files.write(outerJar, buildJar(outer));

            NestedJars.Result result = NestedJars.load(outerJar);
            check("同 id 只保留一个内嵌 jar", result.jars.size() == 2);
            check("同 id 保留高版本", result.duplicates == 1
                    && result.jars.stream().anyMatch(j -> "dup".equals(j.modId)
                    && "2.0".equals(j.version)));

            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "synthetic-shared", new URL[0], ClassLoader.getSystemClassLoader());
            NewFogEnvironmentClassLoader env = new NewFogEnvironmentClassLoader(
                    "synthetic-env", new URL[]{outerJar.toUri().toURL()}, shared, null);

            try (InputStream in = env.getResourceAsStream("probe.txt")) {
                check("同名资源取外层", in != null && "top".equals(readText(in)));
            }
            try (InputStream in = env.getResourceAsStream("probe2.txt")) {
                check("内嵌独有资源可读", in != null && "nested-only".equals(readText(in)));
            }
        } finally {
            deleteTree(dir);
        }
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
     * 读文本
     *
     * @param in 输入流
     * @return 文本
     * @throws IOException 读取失败
     */
    private static String readText(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    /**
     * 去掉 .class 后缀
     *
     * @param entry 条目名
     * @return 类内部名
     */
    private static String stripClass(String entry) {
        return entry.substring(0, entry.length() - ".class".length());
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
