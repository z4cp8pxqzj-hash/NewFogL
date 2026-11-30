package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * PreTransformer - 单个 jar 的预转换
 *
 * 文档依据：11 号文档 3.5 节（可选预转换）、3.8 节（命名空间统一）
 *
 * 职责：
 *   · 把一个 Fabric 模组 jar 里的 class、refmap、accesswidener 统一到 SRG
 *   · 统计转换条数与残留，交给调用方判断是否合格
 *
 * 不负责：
 *   · 遍历房间目录（由 launcher\PreTransformStage 负责）
 *   · 决定是否启用预转换
 *
 * 依赖：
 *   · NewFogClassRemapper - class 字节码改写
 *   · NamespaceMapper     - refmap 与 accesswidener 文本改写
 *
 * 被依赖：
 *   · PreTransformStage  - 预转换阶段逐 jar 调用
 *   · PreTransformSelfTest - 离线验证
 *
 * 单独拆出来的原因：预转换需要在没有 LoaderContext 的环境下也能跑，
 * 否则只能启动整个加载器才能验证，违背"每段都要能离线验证"。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class PreTransformer {

    /** intermediary 名字残留的两种前缀 */
    private static final String[] RESIDUE_MARKERS = {
            "net/minecraft/class_", "net/minecraft/method_"
    };

    /** 常量池解析用的单字节编码：只做字节层面比对，不解释字符集 */
    private static final java.nio.charset.Charset ISO_8859_1 =
            StandardCharsets.ISO_8859_1;

    private PreTransformer() {
    }

    /**
     * 一次转换的统计
     */
    public static final class Stats {
        /** 输出 jar 里的 class 数 */
        public int classes;
        /**
         * 类引用里残留的 intermediary 名字处数
         *
         * 这类残留说明改写没覆盖到，属于硬失败。
         */
        public int residues;
        /**
         * 字符串常量里出现的 intermediary 名字处数
         *
         * 典型来源：模组用 MappingResolver 做运行时解析，把类名当字符串传。
         * 改写器按设计不改 String 常量，所以这类只统计、不判失败，
         * 交由后续的 Mixin / 映射服务替换处理。
         */
        public int stringResidues;
        /** refmap 改写条数 */
        public int refmapRewritten;
        /** refmap 未能解析的条数 */
        public int refmapUnresolved;
        /** accesswidener 直接改写行数 */
        public int awRewritten;
        /** accesswidener 经父链回退命中的行数 */
        public int awInherited;
        /** accesswidener 经签名兜底命中的行数（映射缺行，声明类仍是本类） */
        public int awSignature;
        /** accesswidener 未能解析的行数 */
        public int awUnresolved;
        /** refmap 未解析样例，最多保留 20 条 */
        public final java.util.List<String> refmapSamples = new java.util.ArrayList<>();
        /** accesswidener 未解析样例，最多保留 20 条 */
        public final java.util.List<String> awSamples = new java.util.ArrayList<>();
        /** accesswidener 父链回退样例，最多保留 5 条 */
        public final java.util.List<String> awInheritedSamples = new java.util.ArrayList<>();
        /** 类引用残留样例，最多保留 20 条 */
        public final java.util.List<String> residueSamples = new java.util.ArrayList<>();
        /** 已统一到 SRG 的 accesswidener 文本，供基座访问转换复用 */
        public final java.util.List<String> awTexts = new java.util.ArrayList<>();

        /**
         * 累加另一个统计
         *
         * @param other 另一个统计
         */
        public void add(Stats other) {
            classes += other.classes;
            residues += other.residues;
            stringResidues += other.stringResidues;
            refmapRewritten += other.refmapRewritten;
            refmapUnresolved += other.refmapUnresolved;
            awRewritten += other.awRewritten;
            awInherited += other.awInherited;
            awSignature += other.awSignature;
            awUnresolved += other.awUnresolved;
            mergeSamples(refmapSamples, other.refmapSamples);
            mergeSamples(awSamples, other.awSamples);
            mergeSamples(awInheritedSamples, other.awInheritedSamples);
            mergeSamples(residueSamples, other.residueSamples);
            awTexts.addAll(other.awTexts);
        }

        /**
         * 合并样例，整体上限 20 条
         *
         * @param target 目标列表
         * @param source 来源列表
         */
        private static void mergeSamples(java.util.List<String> target,
                                         java.util.List<String> source) {
            for (String sample : source) {
                if (target.size() >= 20) {
                    return;
                }
                target.add(sample);
            }
        }
    }

    /**
     * 转换单个 jar
     *
     * @param source   源 jar
     * @param target   产物 jar
     * @param remapper 类改写器
     * @param mapper   refmap / accesswidener 改写器
     * @return 本次统计
     * @throws IOException 读写失败
     */
    public static Stats transformJar(Path source, Path target,
                                     NewFogClassRemapper remapper,
                                     NamespaceMapper mapper) throws IOException {
        Stats stats = new Stats();

        try (ZipFile zip = new ZipFile(source.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {

            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    // 目录条目原样保留，避免改变 jar 结构
                    out.putNextEntry(new ZipEntry(entry.getName()));
                    out.closeEntry();
                    continue;
                }

                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }

                String name = entry.getName();
                byte[] written = data;

                if (name.endsWith(".class")) {
                    written = remapper.remap(data);
                    stats.classes++;
                    countResidue(written, stats, name);
                } else if (isRefmap(name)) {
                    int[] stat = new int[2];
                    written = mapper.rewriteRefmap(
                                    new String(data, StandardCharsets.UTF_8), stat,
                                    stats.refmapSamples)
                            .getBytes(StandardCharsets.UTF_8);
                    stats.refmapRewritten += stat[0];
                    stats.refmapUnresolved += stat[1];
                } else if (name.endsWith(".accesswidener")) {
                    int[] stat = new int[4];
                    String rewritten = mapper.rewriteAccessWidener(
                            new String(data, StandardCharsets.UTF_8), stat,
                            stats.awSamples, stats.awInheritedSamples);
                    written = rewritten.getBytes(StandardCharsets.UTF_8);
                    stats.awRewritten += stat[0];
                    stats.awInherited += stat[2];
                    stats.awSignature += stat[3];
                    stats.awUnresolved += stat[1];
                    // 基座的访问转换要用同一份文本，避免两处各转一次出现偏差
                    stats.awTexts.add(rewritten);
                }

                ZipEntry copy = new ZipEntry(name);
                copy.setTime(entry.getTime());
                out.putNextEntry(copy);
                out.write(written);
                out.closeEntry();
            }
        }

        return stats;
    }

    /**
     * 判断是不是 refmap
     *
     * 只认真正的 refmap：文件名以 refmap.json 结尾。像
     * firstperson.refmap.mixins.json 这种名字里带 refmap 的其实是 mixin 配置，
     * 当成 refmap 改写会把配置结构写坏。
     *
     * @param name jar 内条目名
     * @return refmap 返回 true
     */
    static boolean isRefmap(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith("refmap.json")) {
            return false;
        }
        return !lower.endsWith(".mixins.json") && !lower.endsWith(".mixin.json");
    }

    /**
     * 统计 class 字节里的 intermediary 残留
     *
     * 分两类：被 String 常量引用的 Utf8 属于模组自己的字符串（多为
     * MappingResolver 的运行时解析），按设计不改；其余位置的残留说明
     * 类引用没改干净，属于硬失败。
     *
     * @param bytes class 字节
     * @param stats 输出统计
     */
    static void countResidue(byte[] bytes, Stats stats, String entryName) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        if (!parseAndCount(bytes, stats, entryName)) {
            // 常量池解析失败时退化为整体计数：宁可报硬失败，也不能漏
            int hits = countMarkers(new String(bytes, ISO_8859_1));
            stats.residues += hits;
            if (hits > 0 && stats.residueSamples.size() < 20) {
                stats.residueSamples.add(entryName + "（常量池解析失败，整体计数）");
            }
        }
    }

    /**
     * 解析常量池并分类计数
     *
     * @param bytes class 字节
     * @param stats 输出统计
     * @return 解析成功返回 true
     */
    private static boolean parseAndCount(byte[] bytes, Stats stats, String entryName) {
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.ByteArrayInputStream(bytes));
            if (in.readInt() != 0xCAFEBABE) {
                return false;
            }
            in.readUnsignedShort();
            in.readUnsignedShort();

            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            boolean[] asString = new boolean[count];

            int index = 1;
            while (index < count) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1:
                        utf8[index] = in.readUTF();
                        break;
                    case 8:
                        asString[in.readUnsignedShort()] = true;
                        break;
                    case 3:
                    case 4:
                        in.skipBytes(4);
                        break;
                    case 5:
                    case 6:
                        in.skipBytes(8);
                        index += 2;
                        continue;
                    case 7:
                    case 16:
                    case 19:
                    case 20:
                        in.skipBytes(2);
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        in.skipBytes(4);
                        break;
                    case 15:
                        in.skipBytes(3);
                        break;
                    default:
                        return false;
                }
                index++;
            }

            for (int i = 1; i < count; i++) {
                if (utf8[i] == null) {
                    continue;
                }
                int hits = countMarkers(utf8[i]);
                if (hits == 0) {
                    continue;
                }
                if (asString[i]) {
                    stats.stringResidues += hits;
                } else {
                    stats.residues += hits;
                    if (stats.residueSamples.size() < 20) {
                        stats.residueSamples.add(entryName + " → " + abbreviate(utf8[i]));
                    }
                }
            }
            return true;

        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * 截短文本，日志里只保留能定位的前 120 个字符
     *
     * @param text 文本
     * @return 截短后的文本
     */
    private static String abbreviate(String text) {
        return text.length() <= 120 ? text : text.substring(0, 120) + "…";
    }

    /**
     * 数一段文本里出现多少个残留前缀
     *
     * @param text 文本
     * @return 出现次数
     */
    private static int countMarkers(String text) {
        int count = 0;
        for (String marker : RESIDUE_MARKERS) {
            int from = 0;
            while (true) {
                int at = text.indexOf(marker, from);
                if (at < 0) {
                    break;
                }
                count++;
                from = at + marker.length();
            }
        }
        return count;
    }
}
