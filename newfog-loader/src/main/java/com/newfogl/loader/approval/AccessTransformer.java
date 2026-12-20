package com.newfogl.loader.approval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * AccessTransformer - 把 accesswidener 条目应用到基线类
 *
 * 文档依据：11 号文档 3.3 节（ACCESS_TRANSFORMER）、3.5 节（可选预转换）
 *
 * 职责：
 *   · 解析已统一到 SRG 的 accesswidener 文本
 *   · 在基线 jar 的类上改写 access_flags（public / 去 final）
 *   · 统计应用条数、未命中条数与样例
 *
 * 不负责：
 *   · 把 intermediary 名字翻成 SRG（由 NamespaceMapper 先做）
 *   · 拆分或合并 jar（由 PreTransformer / 调用方负责）
 *   · 运行期加载类（本类只改字节）
 *
 * 依赖：
 *   · 无第三方库，直接读写 class 文件
 *
 * 被依赖：
 *   · PreTransformStage - 生成 SRG 基座时调用
 *   · AccessTransformerSelfTest - 离线验证
 *
 * 为什么改基线而不是在运行期转换：
 *   · 文档 3.5 节允许"预检直接把类写到 transformed，游戏 JVM 只加载产物"
 *   · accesswidener 改的是 MC 自己的类；运行期改意味着每类都要过一遍转换，
 *     与"不做运行期翻译层"的目标冲突
 *
 * 改写方式：
 *   · 只改 access_flags 两个字节，类文件长度与其它结构完全不变
 *   · 因此可以原地打补丁，不需要重写常量池，出错面最小
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class AccessTransformer {

    /** 访问标志位，取自 JVMS 4.6 */
    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_PRIVATE = 0x0002;
    private static final int ACC_PROTECTED = 0x0004;
    private static final int ACC_FINAL = 0x0010;

    private AccessTransformer() {
    }

    /**
     * 一次访问转换的统计
     */
    public static final class Stats {
        /** 解析出的规则条数 */
        public int rules;
        /** 实际改到类上的条数 */
        public int applied;
        /** 没找到目标的条数 */
        public int missed;
        /** 输入 jar 的类数 */
        public int classesIn;
        /** 输出 jar 的类数 */
        public int classesOut;
        /** 访问标志发生变化的类数 */
        public int classesChanged;
        /** 未命中样例，最多 20 条 */
        public final List<String> missedSamples = new ArrayList<>();
    }

    /**
     * 一条访问规则
     */
    private static final class Rule {
        /** class / method / field */
        final String type;
        /** 成员名，class 规则为空 */
        final String name;
        /** 成员描述符，class 规则为空 */
        final String desc;
        /** accessible / extendable / mutable */
        final String access;

        Rule(String type, String name, String desc, String access) {
            this.type = type;
            this.name = name;
            this.desc = desc;
            this.access = access;
        }
    }

    /**
     * 应用访问转换
     *
     * @param baseJar 基线 jar（srg jar）
     * @param outJar  输出 jar
     * @param awTexts 已统一到 SRG 的 accesswidener 文本列表
     * @return 统计
     * @throws IOException 读写失败
     */
    public static Stats apply(Path baseJar, Path outJar, List<String> awTexts)
            throws IOException {
        Stats stats = new Stats();

        Map<String, List<Rule>> rules = new LinkedHashMap<>();
        for (String text : awTexts) {
            parseRules(text, rules);
        }
        for (List<Rule> list : rules.values()) {
            stats.rules += list.size();
        }

        // M06-014 修复：先写同目录临时文件，完整落盘后原子替换产物——
        // 中途写坏（磁盘满/进程被杀）时不再以正式产物名留下半成品基线，
        // 写法对齐 PreTransformer
        Path tmp = outJar.resolveSibling(outJar.getFileName() + ".tmp");
        // M06-012-3 修复：记录基线里实际处理过的类，规则的目标类不在基线
        // 时下方补记 missed，不再静默丢统计
        Set<String> processed = new HashSet<>();

        try (ZipFile zip = new ZipFile(baseJar.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {

            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    // 目录条目要原样保留：丢掉会改变 jar 结构，
                    // 按目录名取资源的代码（getResource("xxx/")）会受影响
                    out.putNextEntry(new ZipEntry(entry.getName()));
                    out.closeEntry();
                    continue;
                }

                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }

                String name = entry.getName();
                if (name.endsWith(".class")) {
                    stats.classesIn++;
                    String internal = name.substring(0, name.length() - ".class".length());
                    processed.add(internal);
                    boolean changed = patch(data, rules.get(internal), stats, internal);
                    if (changed) {
                        stats.classesChanged++;
                    }
                }

                ZipEntry copy = new ZipEntry(name);
                copy.setTime(entry.getTime());
                out.putNextEntry(copy);
                out.write(data);
                out.closeEntry();
                if (name.endsWith(".class")) {
                    stats.classesOut++;
                }
            }
        }

        try {
            Files.move(tmp, outJar, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, outJar, StandardCopyOption.REPLACE_EXISTING);
        }

        // M06-012-3：规则目标类不在基线时，整类规则补记未命中并给样例
        for (Map.Entry<String, List<Rule>> e : rules.entrySet()) {
            if (processed.contains(e.getKey())) {
                continue;
            }
            for (Rule rule : e.getValue()) {
                stats.missed++;
                if (stats.missedSamples.size() < 20) {
                    stats.missedSamples.add(e.getKey() + " → " + rule.type
                            + (rule.name == null ? "" : " " + rule.name + rule.desc)
                            + " " + rule.access + "（目标类不在基线）");
                }
            }
        }
        return stats;
    }

    // ------------------------------------------------------------------
    // accesswidener 解析
    // ------------------------------------------------------------------

    /**
     * 解析 accesswidener 文本，按目标类归组
     *
     * @param text  文本（命名空间已经是 SRG）
     * @param rules 输出：类内部名 → 规则列表
     */
    private static void parseRules(String text, Map<String, List<Rule>> rules) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (i == 0 || line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("transitive-")) {
                // 统一后的文本不应再有该前缀；出现说明上游漏了转换，按未解析计入
                continue;
            }

            String[] parts = line.split("\\s+");
            if (parts.length < 3) {
                continue;
            }
            String access = parts[0];
            String type = parts[1];

            if ("class".equals(type)) {
                rules.computeIfAbsent(parts[2], k -> new ArrayList<>())
                        .add(new Rule("class", null, null, access));
            } else if ("method".equals(type) || "field".equals(type)) {
                if (parts.length < 5) {
                    continue;
                }
                rules.computeIfAbsent(parts[2], k -> new ArrayList<>())
                        .add(new Rule(type, parts[3], parts[4], access));
            }
        }
    }

    // ------------------------------------------------------------------
    // class 文件补丁
    // ------------------------------------------------------------------

    /**
     * 给一个类打访问补丁
     *
     * @param data     类字节，原地修改
     * @param rules    该类命中的规则；为空表示无需处理
     * @param stats    统计
     * @param internal 类内部名，仅用于日志与样例
     * @return 是否有标志位被改动
     */
    private static boolean patch(byte[] data, List<Rule> rules, Stats stats,
                                 String internal) {
        if (rules == null || rules.isEmpty()) {
            return false;
        }

        boolean changed = false;
        try {
            Map<String, Integer> fieldFlags = new HashMap<>();
            Map<String, Integer> methodFlags = new HashMap<>();
            int classFlagsOffset = scanLayout(data, fieldFlags, methodFlags);

            for (Rule rule : rules) {
                boolean hit;
                if ("class".equals(rule.type)) {
                    hit = patchFlags(data, classFlagsOffset, rule);
                } else if ("field".equals(rule.type)) {
                    Integer offset = fieldFlags.get(rule.name + ':' + rule.desc);
                    hit = offset != null && patchFlags(data, offset, rule);
                } else {
                    Integer offset = methodFlags.get(rule.name + ':' + rule.desc);
                    hit = offset != null && patchFlags(data, offset, rule);
                }

                if (hit) {
                    stats.applied++;
                    changed = true;
                } else {
                    stats.missed++;
                    if (stats.missedSamples.size() < 20) {
                        stats.missedSamples.add(internal + " → " + rule.type
                                + (rule.name == null ? "" : " " + rule.name + rule.desc)
                                + " " + rule.access);
                    }
                }
            }
        } catch (RuntimeException e) {
            // 类文件结构不认识时整类跳过，并计入未命中，不静默吞掉
            stats.missed += rules.size();
            if (stats.missedSamples.size() < 20) {
                stats.missedSamples.add(internal + " → 解析失败: " + e.getMessage());
            }
        }
        return changed;
    }

    /**
     * 按规则改写一处 access_flags
     *
     * @param data   类字节
     * @param offset access_flags 的起始下标
     * @param rule   规则
     * @return 是否真的改动
     */
    private static boolean patchFlags(byte[] data, int offset, Rule rule) {
        int flags = readU2(data, offset);
        int updated = flags;

        switch (rule.access) {
            case "accessible":
                updated = (flags & ~(ACC_PRIVATE | ACC_PROTECTED)) | ACC_PUBLIC;
                break;
            case "extendable":
            case "mutable":
                updated = flags & ~ACC_FINAL;
                break;
            default:
                return false;
        }

        if (updated == flags) {
            // 已经是目标状态，算命中但不算改动
            return true;
        }
        writeU2(data, offset, updated);
        return true;
    }

    /**
     * 扫描类结构，记录类与成员访问标志的位置
     *
     * @param data        类字节
     * @param fieldFlags  输出：字段 name:desc → 标志位置
     * @param methodFlags 输出：方法 name:desc → 标志位置
     * @return 类自身的访问标志位置
     */
    private static int scanLayout(byte[] data,
                                  Map<String, Integer> fieldFlags,
                                  Map<String, Integer> methodFlags) {
        int pos = 0;
        if (readU4(data, pos) != 0xCAFEBABE) {
            throw new IllegalStateException("不是 class 文件");
        }
        pos += 8;

        int cpCount = readU2(data, pos);
        pos += 2;

        String[] utf8 = new String[cpCount];
        int index = 1;
        while (index < cpCount) {
            int tag = data[pos] & 0xFF;
            pos++;
            switch (tag) {
                case 1:
                    int length = readU2(data, pos);
                    pos += 2;
                    utf8[index] = new String(data, pos, length,
                            java.nio.charset.StandardCharsets.UTF_8);
                    pos += length;
                    break;
                case 3:
                case 4:
                    pos += 4;
                    break;
                case 5:
                case 6:
                    pos += 8;
                    index += 2;
                    continue;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    pos += 4;
                    break;
                case 15:
                    pos += 3;
                    break;
                default:
                    throw new IllegalStateException("未知常量池标签: " + tag);
            }
            index++;
        }

        int classFlagsOffset = pos;
        pos += 2;  // access_flags
        pos += 2;  // this_class
        pos += 2;  // super_class

        int interfaces = readU2(data, pos);
        pos += 2 + interfaces * 2;

        int fields = readU2(data, pos);
        pos += 2;
        for (int i = 0; i < fields; i++) {
            int flagsOffset = pos;
            pos += 2;
            String name = text(utf8, readU2(data, pos));
            String desc = text(utf8, readU2(data, pos + 2));
            pos += 4;
            fieldFlags.put(name + ':' + desc, flagsOffset);
            pos = skipAttributes(data, pos);
        }

        int methods = readU2(data, pos);
        pos += 2;
        for (int i = 0; i < methods; i++) {
            int flagsOffset = pos;
            pos += 2;
            String name = text(utf8, readU2(data, pos));
            String desc = text(utf8, readU2(data, pos + 2));
            pos += 4;
            methodFlags.put(name + ':' + desc, flagsOffset);
            pos = skipAttributes(data, pos);
        }

        return classFlagsOffset;
    }

    /**
     * 跳过属性表
     *
     * @param data 类字节
     * @param pos  属性数量所在位置
     * @return 属性表之后的位置
     */
    private static int skipAttributes(byte[] data, int pos) {
        int count = readU2(data, pos);
        int cursor = pos + 2;
        for (int i = 0; i < count; i++) {
            cursor += 2;                     // attribute_name_index
            int length = readU4(data, cursor);
            cursor += 4 + length;
        }
        return cursor;
    }

    private static String text(String[] utf8, int index) {
        if (index <= 0 || index >= utf8.length || utf8[index] == null) {
            return "";
        }
        return utf8[index];
    }

    private static int readU2(byte[] data, int pos) {
        return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
    }

    private static int readU4(byte[] data, int pos) {
        return ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
    }

    private static void writeU2(byte[] data, int pos, int value) {
        data[pos] = (byte) ((value >>> 8) & 0xFF);
        data[pos + 1] = (byte) (value & 0xFF);
    }
}
