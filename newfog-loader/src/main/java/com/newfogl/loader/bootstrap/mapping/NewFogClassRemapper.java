package com.newfogl.loader.bootstrap.mapping;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NewFogClassRemapper - 类文件重写器
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 11.2 节（沙盒隔离）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *
 * 职责：
 *   · 把模组 class 里引用到的类名、字段名、方法名、描述符翻成运行时名字
 *   · 不引入任何第三方库：直接解析常量池并改写
 *   · 出问题会让 JVM 校验器在 defineClass 时立刻报错，不会静默跑歪
 *
 * 不负责：
 *   · 名字表本身（由 IntermediaryMappings / MojangSrgMappings 提供）
 *   · 从 jar 里读字节（由环境类加载器负责）
 *   · Mixin 的 refmap（B4 阶段单独处理）
 *
 * 被依赖：
 *   · NewFogEnvironmentClassLoader - findClass 前调用
 *
 * 改写策略（常量池索引不能变，字节码里全是索引）：
 *   1. 常量池条目原样保留，索引不变
 *   2. 类名与描述符所在的 Utf8 就地改写：引用它的 Class、NameAndType、
 *      以及各类属性都会自动跟着变。被 String 常量引用的 Utf8 除外，
 *      避免把字符串字面量改坏
 *   3. 成员名不能就地改：同一个 method_1234 在不同 owner 下对应不同混淆名。
 *      做法是追加新的 Utf8 与 NameAndType，再把 Fieldref / Methodref 指过去
 *
 * 为什么不用 ASM：
 *   · 项目不引第三方依赖；B4 的 Mixin 需要 ASM 时由 Fabric 的库提供，
 *     不必打进 loader jar
 *   · 这里只改名字、不做结构变换，自己解析常量池足够
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NewFogClassRemapper {

    private static final int TAG_UTF8 = 1;
    private static final int TAG_INTEGER = 3;
    private static final int TAG_FLOAT = 4;
    private static final int TAG_LONG = 5;
    private static final int TAG_DOUBLE = 6;
    private static final int TAG_CLASS = 7;
    private static final int TAG_STRING = 8;
    private static final int TAG_FIELDREF = 9;
    private static final int TAG_METHODREF = 10;
    private static final int TAG_INTERFACE_METHODREF = 11;
    private static final int TAG_NAME_AND_TYPE = 12;
    private static final int TAG_METHOD_HANDLE = 15;
    private static final int TAG_METHOD_TYPE = 16;
    private static final int TAG_DYNAMIC = 17;
    private static final int TAG_INVOKE_DYNAMIC = 18;
    private static final int TAG_MODULE = 19;
    private static final int TAG_PACKAGE = 20;

    private final NameMapper mapper;

    /** 累计改写过多少个类，供日志统计；M05-004 修复时一并原子化（环境加载器并行 defineClass） */
    private final java.util.concurrent.atomic.AtomicInteger remappedClasses =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 累计改过多少处名字 */
    private final java.util.concurrent.atomic.AtomicInteger remappedNames =
            new java.util.concurrent.atomic.AtomicInteger();
    /**
     * 查了映射但没查到的引用数（M05-004 修复：未映射静默保留源名会把
     * 问题推迟到链接期，这里计数并留样例，供摘要与排查）
     */
    private final java.util.concurrent.atomic.AtomicInteger unmappedReferences =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 未解析样例，最多留 5 条 */
    private final java.util.Set<String> unmappedSamples =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    /**
     * @param mapper 名字翻译表
     */
    public NewFogClassRemapper(NameMapper mapper) {
        this.mapper = mapper;
    }

    /** 已改写的类数 */
    public int remappedClasses() {
        return remappedClasses.get();
    }

    /** 已改写的名字处数 */
    public int remappedNames() {
        return remappedNames.get();
    }

    /** 查表未命中的引用数（类名 + 描述符内类 + 成员） */
    public int unmappedReferences() {
        return unmappedReferences.get();
    }

    /** 未解析引用样例（最多 5 条，只读副本） */
    public java.util.List<String> unmappedSamples() {
        synchronized (unmappedSamples) {
            return new java.util.ArrayList<>(unmappedSamples);
        }
    }

    /** 记一条未解析引用 */
    private void recordUnmapped(String kind, String reference) {
        unmappedReferences.incrementAndGet();
        synchronized (unmappedSamples) {
            if (unmappedSamples.size() < 5) {
                unmappedSamples.add(kind + " " + reference);
            }
        }
    }

    /**
     * 重写一个类文件
     *
     * @param original 原始字节
     * @return 改写后的字节；无需改写时返回原数组
     * @throws IOException 类文件格式不认识
     */
    public byte[] remap(byte[] original) throws IOException {
        if (original == null || original.length < 10) {
            return original;
        }

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(original));
        if (in.readInt() != 0xCAFEBABE) {
            return original;
        }
        int minor = in.readUnsignedShort();
        int major = in.readUnsignedShort();
        int poolCount = in.readUnsignedShort();

        List<Entry> entries = new ArrayList<>(poolCount);
        entries.add(null); // 索引 0 不使用

        int index = 1;
        while (index < poolCount) {
            int tag = in.readUnsignedByte();
            Entry entry = new Entry(tag);

            if (tag == TAG_UTF8) {
                entry.text = in.readUTF();
            } else if (tag == TAG_INTEGER || tag == TAG_FLOAT) {
                entry.a = in.readInt();
            } else if (tag == TAG_LONG || tag == TAG_DOUBLE) {
                entry.a = in.readLong();
                // long / double 占两个槽位：写一个条目，补一个空槽，索引 +2
                entries.add(entry);
                entries.add(null);
                index += 2;
                continue;
            } else if (tag == TAG_CLASS || tag == TAG_STRING || tag == TAG_METHOD_TYPE
                    || tag == TAG_MODULE || tag == TAG_PACKAGE) {
                entry.a = in.readUnsignedShort();
            } else if (tag == TAG_FIELDREF || tag == TAG_METHODREF
                    || tag == TAG_INTERFACE_METHODREF || tag == TAG_NAME_AND_TYPE
                    || tag == TAG_DYNAMIC || tag == TAG_INVOKE_DYNAMIC) {
                entry.a = in.readUnsignedShort();
                entry.b = in.readUnsignedShort();
            } else if (tag == TAG_METHOD_HANDLE) {
                entry.a = in.readUnsignedByte();
                entry.b = in.readUnsignedShort();
            } else {
                throw new IOException("未知常量池标签: " + tag + "（索引 " + index + "）");
            }

            entries.add(entry);
            index++;
        }

        // 常量池之后的内容（访问标志、字段、方法、属性）整体保留
        byte[] tail = in.readAllBytes();

        // 记住每处 Utf8 的原始文本：查表必须用源名字空间，
        // 而第 2 步会把类名就地改成目标名字空间
        String[] source = new String[entries.size()];
        for (int i = 1; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry != null && entry.tag == TAG_UTF8) {
                source[i] = entry.text;
            }
        }

        // 被 String 常量引用的 Utf8 不能改
        boolean[] asString = new boolean[entries.size()];
        for (Entry entry : entries) {
            if (entry != null && entry.tag == TAG_STRING
                    && entry.a > 0 && entry.a < asString.length) {
                asString[(int) entry.a] = true;
            }
        }

        // 第 2 步：类名与描述符就地改写
        int nameHits = 0;
        for (int i = 1; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry == null || entry.tag != TAG_UTF8 || asString[i]) {
                continue;
            }
            String text = entry.text;
            if (text == null || text.isEmpty()) {
                continue;
            }
            String replaced = remapText(text);
            if (!replaced.equals(text)) {
                entry.text = replaced;
                nameHits++;
            }
        }

        // 第 3 步：成员引用按 owner + 源描述符查表
        AppendablePool pool = new AppendablePool(entries.size());
        for (int i = 1; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry == null) {
                continue;
            }
            if (entry.tag == TAG_FIELDREF || entry.tag == TAG_METHODREF
                    || entry.tag == TAG_INTERFACE_METHODREF) {
                nameHits += rewriteMemberRef(entries, source, entry, pool);
            }
        }

        List<Entry> finalEntries = pool.applyTo(entries);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(original.length + 256);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0xCAFEBABE);
        out.writeShort(minor);
        out.writeShort(major);
        out.writeShort(finalEntries.size());

        for (int i = 1; i < finalEntries.size(); i++) {
            Entry entry = finalEntries.get(i);
            if (entry == null) {
                continue;
            }
            out.writeByte(entry.tag);
            switch (entry.tag) {
                case TAG_UTF8:
                    out.writeUTF(entry.text == null ? "" : entry.text);
                    break;
                case TAG_INTEGER:
                case TAG_FLOAT:
                    out.writeInt((int) entry.a);
                    break;
                case TAG_LONG:
                case TAG_DOUBLE:
                    out.writeLong(entry.a);
                    break;
                case TAG_CLASS:
                case TAG_STRING:
                case TAG_METHOD_TYPE:
                case TAG_MODULE:
                case TAG_PACKAGE:
                    out.writeShort((int) entry.a);
                    break;
                case TAG_FIELDREF:
                case TAG_METHODREF:
                case TAG_INTERFACE_METHODREF:
                case TAG_NAME_AND_TYPE:
                case TAG_DYNAMIC:
                case TAG_INVOKE_DYNAMIC:
                    out.writeShort((int) entry.a);
                    out.writeShort((int) entry.b);
                    break;
                case TAG_METHOD_HANDLE:
                    out.writeByte((int) entry.a);
                    out.writeShort((int) entry.b);
                    break;
                default:
                    break;
            }
        }

        out.write(tail);
        out.flush();

        if (nameHits > 0) {
            remappedClasses.incrementAndGet();
            remappedNames.addAndGet(nameHits);
        }
        return bytes.toByteArray();
    }

    /**
     * 改写一个成员引用
     *
     * @param entries 常量池
     * @param source  各 Utf8 的原始文本
     * @param entry   引用条目
     * @param pool    追加池
     * @return 本次改动了几个名字
     */
    private int rewriteMemberRef(List<Entry> entries, String[] source,
                                 Entry entry, AppendablePool pool) {
        Entry ownerClass = entryAt(entries, (int) entry.a);
        Entry nameAndType = entryAt(entries, (int) entry.b);
        if (ownerClass == null || nameAndType == null
                || nameAndType.tag != TAG_NAME_AND_TYPE) {
            return 0;
        }

        int ownerNameIndex = (int) ownerClass.a;
        int sourceNameIndex = (int) nameAndType.a;
        int sourceDescIndex = (int) nameAndType.b;

        String owner = textAt(source, ownerNameIndex);
        String name = textAt(source, sourceNameIndex);
        String desc = textAt(source, sourceDescIndex);
        if (owner.isEmpty() || name.isEmpty() || desc.isEmpty()) {
            return 0;
        }

        String mapped = (entry.tag == TAG_FIELDREF)
                ? mapper.mapField(owner, name, desc)
                : mapper.mapMethod(owner, name, desc);
        if (mapped == null) {
            // M05-004：未映射不再静默——保留源名属事实行为，但必须计数
            // 留样，否则问题被推迟到链接期 NoSuchFieldError/NoSuchMethodError
            recordUnmapped(entry.tag == TAG_FIELDREF ? "字段" : "方法",
                    owner + '.' + name + ':' + desc);
            return 0;
        }
        if (mapped.equals(name)) {
            return 0;
        }

        int newNameIndex = pool.utf8(mapped);
        entry.b = pool.nameAndType(newNameIndex, sourceDescIndex);
        return 1;
    }

    /**
     * 改写一段可能包含类名的文本
     *
     * 两种形态：
     *   · 裸类名：net/minecraft/class_1297
     *   · 描述符或泛型签名：(Lnet/minecraft/class_1;I)V、Lnet/minecraft/class_1<TT;>;
     *
     * @param text 原始文本
     * @return 改写后的文本；无需改写时原样返回
     */
    private String remapText(String text) {
        // 裸类名
        if (text.startsWith("net/minecraft/") || text.startsWith("com/mojang/")) {
            String mapped = mapper.mapClass(text);
            if (mapped == null) {
                // M05-004：保留源名必须可见
                recordUnmapped("类", text);
            }
            return mapped != null ? mapped : text;
        }

        // 描述符与签名：只认 L...; 形式的类
        if (text.indexOf('L') < 0) {
            return text;
        }

        StringBuilder out = new StringBuilder(text.length() + 8);
        int i = 0;
        boolean touched = false;

        while (i < text.length()) {
            char c = text.charAt(i);
            if (c != 'L') {
                out.append(c);
                i++;
                continue;
            }

            int end = scanClassNameEnd(text, i);
            if (end < 0) {
                // 这个 L 不是类名开头（例如方法名 RenderList 里的大写 L），
                // 只跳过它本身继续扫，不能把剩余整段原样吐出去，
                // 否则同一段文本里后面真正的类名就漏改了
                out.append(c);
                i++;
                continue;
            }

            String name = text.substring(i + 1, end);
            String mapped = mapper.mapClass(name);
            if (mapped != null) {
                touched = true;
                out.append('L').append(mapped);
            } else {
                // M05-004：描述符内类未映射同样计数留样
                recordUnmapped("描述符类", name);
                out.append('L').append(name);
            }
            i = end;
        }

        return touched ? out.toString() : text;
    }

    /**
     * 从 L 之后扫到类名结束
     *
     * @param text  文本
     * @param start 'L' 的下标
     * @return 类名结束下标（指向 '&lt;' 或 ';'）；不是类名时返回 -1
     */
    private static int scanClassNameEnd(String text, int start) {
        int i = start + 1;
        if (i >= text.length()) {
            return -1;
        }
        // T...; 是泛型变量，不是类名
        if (text.charAt(i) == ':') {
            return -1;
        }
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ';' || c == '<') {
                return i;
            }
            if (c == '/' || c == '$' || Character.isJavaIdentifierPart(c)) {
                i++;
                continue;
            }
            return -1;
        }
        return -1;
    }

    private static Entry entryAt(List<Entry> entries, int index) {
        if (index <= 0 || index >= entries.size()) {
            return null;
        }
        return entries.get(index);
    }

    private static String textAt(String[] source, int index) {
        if (source == null || index <= 0 || index >= source.length || source[index] == null) {
            return "";
        }
        return source[index];
    }

    /**
     * 常量池条目
     */
    private static final class Entry {
        final int tag;
        String text;
        long a;
        long b;

        Entry(int tag) {
            this.tag = tag;
        }
    }

    /**
     * 追加池：负责在常量池末尾新增 Utf8 / NameAndType
     */
    private final class AppendablePool {

        private final int baseCount;
        private final List<Entry> appended = new ArrayList<>();
        private final Map<String, Integer> utf8Index = new HashMap<>();
        private final Map<String, Integer> nameAndTypeIndex = new HashMap<>();

        AppendablePool(int baseCount) {
            this.baseCount = baseCount;
        }

        /**
         * 取或追加一个 Utf8
         *
         * @param text 文本
         * @return 常量池下标
         */
        int utf8(String text) {
            Integer existing = utf8Index.get(text);
            if (existing != null) {
                return existing;
            }
            Entry entry = new Entry(TAG_UTF8);
            entry.text = text;
            int index = baseCount + appended.size();
            appended.add(entry);
            utf8Index.put(text, index);
            return index;
        }

        /**
         * 取或追加一个 NameAndType
         *
         * @param nameIndex 名字 Utf8 下标
         * @param descIndex 描述符 Utf8 下标
         * @return 常量池下标
         */
        int nameAndType(int nameIndex, int descIndex) {
            String key = nameIndex + ":" + descIndex;
            Integer existing = nameAndTypeIndex.get(key);
            if (existing != null) {
                return existing;
            }
            Entry entry = new Entry(TAG_NAME_AND_TYPE);
            entry.a = nameIndex;
            entry.b = descIndex;
            int index = baseCount + appended.size();
            appended.add(entry);
            nameAndTypeIndex.put(key, index);
            return index;
        }

        /**
         * 把追加项拼到原常量池后面
         *
         * @param original 原常量池
         * @return 完整常量池
         */
        List<Entry> applyTo(List<Entry> original) {
            List<Entry> all = new ArrayList<>(original.size() + appended.size());
            all.addAll(original);
            all.addAll(appended);
            return all;
        }
    }
}
