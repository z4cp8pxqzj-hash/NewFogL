package com.newfogl.loader.jij;

import com.newfogl.loader.util.Json;
import com.newfogl.loader.version.ModVersion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * NestedJars - jar-in-jar 的解析与去重
 *
 * 文档依据：Fabric 的 jar-in-jar 规范（fabric.mod.json 的 jars 字段、
 *           META-INF/jars/ 约定）、Forge / NeoForge 的 META-INF/jarjar/ 约定、
 *           11 号文档 3.3 节（目标判定需要知道"目标由哪个模组提供"）
 *
 * 职责：
 *   · 从一个外层 jar 里读出内嵌 jar 的字节与条目表
 *   · 读内嵌 jar 自己的 modId 与版本
 *   · 按 modId 去重：同 id 保留版本较高者，并记录被丢弃的
 *
 * 不负责：
 *   · 内嵌模组的发现与入口初始化（由 bootstrap\ModDiscovery 负责）
 *   · 内嵌 jar 里的类重映射（由使用方按房间命名空间处理）
 *   · 递归嵌套（规范禁止内嵌 jar 再带内嵌 jar，这里也不递归）
 *
 * 来源顺序：
 *   1. fabric.mod.json 的 jars 字段（规范声明的路径，优先）
 *   2. META-INF/jars/ 下的 *.jar（Fabric 的默认位置）
 *   3. META-INF/jarjar/ 下的 *.jar（Forge / NeoForge）
 *
 * 为什么整个读进内存：
 *   ZipInputStream 不能随机访问内嵌 jar 的条目，而类加载必须随机取类。
 *   内嵌 jar 总量通常在几 MB 量级，直接建"条目名 → 字节"的表最简单，
 *   也避免往磁盘写临时文件。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NestedJars {

    /** Fabric 的内嵌 jar 目录 */
    private static final String FABRIC_DIR = "META-INF/jars/";

    /** Forge / NeoForge 的内嵌 jar 目录 */
    private static final String FORGE_DIR = "META-INF/jarjar/";

    /** 外层清单 */
    private static final String FABRIC_MOD_JSON = "fabric.mod.json";

    /** Forge / NeoForge 清单里的 modId */
    private static final Pattern TOML_MOD_ID =
            Pattern.compile("(?m)^\\s*modId\\s*=\\s*[\"']([^\"']+)[\"']");

    /** 去重样例上限 */
    private static final int MAX_SAMPLES = 10;

    /** M06-013：内嵌 jar 解压总量上限（128 MB），防压缩炸弹 */
    private static final long MAX_UNPACKED_BYTES = 128L * 1024 * 1024;

    private NestedJars() {
    }

    /**
     * 一个内嵌 jar
     */
    public static final class NestedJar {

        /** 在外层 jar 里的路径 */
        public final String path;
        /** 内嵌模组的 id，读不到为空串 */
        public final String modId;
        /** 内嵌模组的版本，读不到为空串 */
        public final String version;
        /** 条目名 → 字节，只含文件条目 */
        public final Map<String, byte[]> entries;

        NestedJar(String path, String modId, String version, Map<String, byte[]> entries) {
            this.path = path;
            this.modId = modId;
            this.version = version;
            this.entries = Map.copyOf(entries);
        }

        /**
         * 类文件条目数
         *
         * @return 以 .class 结尾的条目数
         */
        public int classCount() {
            int count = 0;
            for (String name : entries.keySet()) {
                if (name.endsWith(".class")) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * 一次解析的结果
     */
    public static final class Result {

        /** 去重后保留的内嵌 jar，按来源顺序 */
        public final List<NestedJar> jars;
        /** 发现的路径数（去重前） */
        public final int discovered;
        /** 因同 id 被丢弃的数量 */
        public final int duplicates;
        /** 丢弃样例 */
        public final List<String> samples;

        Result(List<NestedJar> jars, int discovered, int duplicates,
               List<String> samples) {
            this.jars = List.copyOf(jars);
            this.discovered = discovered;
            this.duplicates = duplicates;
            this.samples = List.copyOf(samples);
        }

        /**
         * 内嵌类的总数
         *
         * @return 类文件条目总数
         */
        public int classCount() {
            int count = 0;
            for (NestedJar jar : jars) {
                count += jar.classCount();
            }
            return count;
        }
    }

    /**
     * 解析一个外层 jar 的内嵌 jar
     *
     * @param outerJar 外层 jar
     * @return 结果
     * @throws IOException 外层 jar 打不开
     */
    public static Result load(Path outerJar) throws IOException {
        try (ZipFile zip = new ZipFile(outerJar.toFile())) {
            return load(zip);
        }
    }

    /**
     * 解析一个已打开的外层 jar
     *
     * @param outer 外层 jar
     * @return 结果
     * @throws IOException 读取失败
     */
    public static Result load(ZipFile outer) throws IOException {
        List<String> paths = collectPaths(outer);
        String outerId = readId(readText(outer, FABRIC_MOD_JSON));

        Map<String, byte[]> raw = new LinkedHashMap<>();
        for (String path : paths) {
            byte[] bytes = readBytes(outer, path);
            if (bytes != null) {
                raw.put(path, bytes);
            }
        }

        Map<String, NestedJar> chosen = new LinkedHashMap<>();
        int duplicates = 0;
        List<String> samples = new ArrayList<>();

        for (Map.Entry<String, byte[]> entry : raw.entrySet()) {
            Map<String, byte[]> entries = readEntries(entry.getValue());
            String id = readId(text(entries, FABRIC_MOD_JSON));
            String version = readVersion(text(entries, FABRIC_MOD_JSON));
            if (id.isEmpty()) {
                id = readTomlId(text(entries, "META-INF/mods.toml"));
            }

            NestedJar jar = new NestedJar(entry.getKey(), id, version, entries);

            // 没有 id 的无法参与去重，照常保留
            if (id.isEmpty()) {
                chosen.put(entry.getKey(), jar);
                continue;
            }
            if (id.equals(outerId)) {
                duplicates++;
                addSample(samples, "与外层同 id，丢弃: " + entry.getKey() + " " + id);
                continue;
            }

            NestedJar existing = chosen.get(id);
            if (existing == null) {
                chosen.put(id, jar);
                continue;
            }
            duplicates++;
            if (compareVersion(version, existing.version) > 0) {
                chosen.put(id, jar);
                addSample(samples, "同 id 保留高版本: " + id + " "
                        + existing.version + " → " + version + "（" + entry.getKey() + "）");
            } else {
                addSample(samples, "同 id 丢弃低版本: " + id + " " + version
                        + "（" + entry.getKey() + "，保留 " + existing.version + "）");
            }
        }

        return new Result(new ArrayList<>(chosen.values()), raw.size(), duplicates, samples);
    }

    /**
     * 收集内嵌 jar 的路径
     *
     * 声明优先，再补目录发现；两者都按原顺序，不重复。
     *
     * @param outer 外层 jar
     * @return 路径列表
     */
    private static List<String> collectPaths(ZipFile outer) {
        Set<String> paths = new LinkedHashSet<>();

        String fabricJson = readText(outer, FABRIC_MOD_JSON);
        if (fabricJson != null) {
            try {
                Map<String, Object> root = Json.asObject(Json.parse(fabricJson));
                for (Object item : Json.array(root, "jars")) {
                    if (item instanceof String) {
                        String path = ((String) item).trim();
                        if (!path.isEmpty()) {
                            paths.add(path);
                        }
                    } else if (item instanceof Map) {
                        String path = Json.string(Json.asObject(item), "file", "");
                        if (!path.isEmpty()) {
                            paths.add(path);
                        }
                    }
                }
            } catch (RuntimeException e) {
                // 清单格式不对时只靠目录发现
            }
        }

        List<String> discovered = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = outer.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            if ((name.startsWith(FABRIC_DIR) || name.startsWith(FORGE_DIR))
                    && lower.endsWith(".jar")) {
                discovered.add(name);
            }
        }
        discovered.sort(String::compareTo);
        paths.addAll(discovered);

        return new ArrayList<>(paths);
    }

    /**
     * 读一个内嵌 jar 的条目表
     *
     * M06-013 修复：条目名做路径安全校验（拒绝绝对路径、盘符与 ".."
     * 穿越），解压总量设上限——恶意内嵌 jar 不能再用压缩炸弹或路径
     * 注入撑爆扫描进程；任何一条命中即整包按损坏处理（空表，由调用
     * 方计数）
     *
     * @param bytes 内嵌 jar 字节
     * @return 条目名 → 字节；损坏的 jar 返回空表
     */
    private static Map<String, byte[]> readEntries(byte[] bytes) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long totalUnpacked = 0L;
        try (ZipInputStream zin = new ZipInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (isUnsafeEntryName(name)) {
                    throw new IllegalStateException("内嵌 jar 条目名不安全: " + name);
                }
                byte[] data = zin.readAllBytes();
                totalUnpacked += data.length;
                if (totalUnpacked > MAX_UNPACKED_BYTES) {
                    throw new IllegalStateException(
                            "内嵌 jar 解压总量超上限 " + MAX_UNPACKED_BYTES + " 字节");
                }
                entries.put(name, data);
            }
        } catch (IOException | RuntimeException e) {
            // 损坏的内嵌 jar 按空表处理，由调用方计数
            return new LinkedHashMap<>();
        }
        return entries;
    }

    /**
     * 条目名是否不安全
     *
     * @param name zip 条目名
     * @return 绝对路径、盘符或 ".." 路径段时为 true
     */
    private static boolean isUnsafeEntryName(String name) {
        if (name == null || name.isEmpty()) {
            return true;
        }
        if (name.startsWith("/") || name.startsWith("\\") || name.contains(":")) {
            return true;
        }
        for (String part : name.split("[/\\\\]")) {
            if ("..".equals(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 读内嵌模组的 id
     *
     * @param fabricJson 内嵌 jar 的 fabric.mod.json，可为空
     * @return id；读不到返回空串
     */
    private static String readId(String fabricJson) {
        if (fabricJson == null) {
            return "";
        }
        try {
            Map<String, Object> root = Json.asObject(Json.parse(fabricJson));
            return Json.string(root, "id", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 读内嵌模组的版本
     *
     * @param fabricJson 内嵌 jar 的 fabric.mod.json，可为空
     * @return 版本；读不到返回空串
     */
    private static String readVersion(String fabricJson) {
        if (fabricJson == null) {
            return "";
        }
        try {
            Map<String, Object> root = Json.asObject(Json.parse(fabricJson));
            return Json.string(root, "version", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 读 mods.toml 的 modId
     *
     * @param toml 文本，可为空
     * @return modId；读不到返回空串
     */
    private static String readTomlId(String toml) {
        if (toml == null) {
            return "";
        }
        Matcher matcher = TOML_MOD_ID.matcher(toml);
        return matcher.find() ? matcher.group(1) : "";
    }

    /**
     * 比较版本，高者优先
     *
     * @param left  版本 A
     * @param right 版本 B
     * @return 正数表示 A 更高
     */
    private static int compareVersion(String left, String right) {
        try {
            return ModVersion.parse(left).compareTo(ModVersion.parse(right));
        } catch (RuntimeException e) {
            return left.compareTo(right);
        }
    }

    /**
     * 记一条去重样例
     *
     * @param samples 样例列表
     * @param text    描述
     */
    private static void addSample(List<String> samples, String text) {
        if (samples.size() < MAX_SAMPLES) {
            samples.add(text);
        }
    }

    /**
     * 从内存条目表取文本
     *
     * @param entries 条目表
     * @param name    条目名
     * @return 文本；没有返回 null
     */
    private static String text(Map<String, byte[]> entries, String name) {
        byte[] bytes = entries.get(name);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 读外层 jar 的文本条目
     *
     * @param zip  外层 jar
     * @param name 条目名
     * @return 文本；没有返回 null
     */
    private static String readText(ZipFile zip, String name) {
        byte[] bytes = readBytes(zip, name);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 读外层 jar 的条目字节
     *
     * @param zip  外层 jar
     * @param name 条目名
     * @return 字节；没有返回 null
     */
    private static byte[] readBytes(ZipFile zip, String name) {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, entry.getSize() > 0
                    ? (int) entry.getSize() : 1024));
            in.transferTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }
}
