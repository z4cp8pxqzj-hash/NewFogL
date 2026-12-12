package com.newfogl.loader.bootstrap.mapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * IntermediaryMappings - intermediary 与混淆名的对照表
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 11.2 节（沙盒隔离）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *
 * 职责：
 *   · 解析 Fabric 的 intermediary jar 里的 mappings/mappings.tiny（tiny v1）
 *   · 提供 intermediary 名 → 混淆名 的类、字段、方法查询
 *   · 提供混淆名 → intermediary 的反向查询（Forge 兼容层要用）
 *
 * 不负责：
 *   · 读取 class 文件（由 NewFogClassRemapper 负责）
 *   · 字节码改写（同上）
 *   · Mojang 官方名与 SRG 名（那是 Forge 那一路的映射，后续阶段接入）
 *
 * 被依赖：
 *   · NewFogEnvironmentClassLoader - 加载模组类前用它做重映射
 *
 * 为什么需要：
 *   · Fabric 模组编译时用的是 intermediary 名（net/minecraft/class_1297）
 *   · 原版 jar 里是混淆名（bjg），两者必须靠这张表对上
 *   · 官方 Knot 平时干的就是这件事；B 路线要自己做，所以先把表建起来
 *
 * tiny v1 格式（Tab 分隔）：
 *   v1  official  intermediary
 *   CLASS   <official> <intermediary>
 *   FIELD   <ownerOfficial> <descOfficial> <official> <intermediary>
 *   METHOD  <ownerOfficial> <descOfficial> <official> <intermediary>
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class IntermediaryMappings implements NameMapper {

    /** tiny 文件在 jar 里的位置 */
    private static final String TINY_ENTRY = "mappings/mappings.tiny";

    /** 混淆类名 → intermediary 类名 */
    private final Map<String, String> obfToIntermediaryClass = new HashMap<>();
    /** intermediary 类名 → 混淆类名 */
    private final Map<String, String> intermediaryToObfClass = new HashMap<>();
    /** 字段：intermediary 键 → 混淆名 */
    private final Map<String, String> fieldToObf = new HashMap<>();
    /** 方法：intermediary 键 → 混淆名 */
    private final Map<String, String> methodToObf = new HashMap<>();
    /** 反向字段：混淆键 → intermediary 名 */
    private final Map<String, String> fieldToIntermediary = new HashMap<>();
    /** 反向方法：混淆键 → intermediary 名 */
    private final Map<String, String> methodToIntermediary = new HashMap<>();

    private IntermediaryMappings() {
    }

    /**
     * 从 intermediary jar 读取映射
     *
     * @param intermediaryJar intermediary 的 jar 路径
     * @return 映射表
     * @throws IOException 文件读不了或格式不认识
     */
    public static IntermediaryMappings load(Path intermediaryJar) throws IOException {
        try (ZipFile zip = new ZipFile(intermediaryJar.toFile())) {
            ZipEntry entry = zip.getEntry(TINY_ENTRY);
            if (entry == null) {
                throw new IOException("intermediary jar 里没有 " + TINY_ENTRY);
            }
            try (InputStream in = zip.getInputStream(entry);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                return parse(reader);
            }
        }
    }

    /**
     * 解析 tiny v1 文本
     *
     * 分三步：先建类映射，再用类映射把描述符翻成 intermediary 空间，
     * 最后建成员映射。顺序不能反：成员键里的描述符依赖类映射
     *
     * @param reader 文本读取器
     * @return 映射表
     * @throws IOException 读取失败
     */
    private static IntermediaryMappings parse(BufferedReader reader) throws IOException {
        IntermediaryMappings mappings = new IntermediaryMappings();

        // 第一遍：类映射
        String header = reader.readLine();
        if (header == null || !header.startsWith("v1")) {
            throw new IOException("不是 tiny v1 格式: " + header);
        }

        // 成员行要先缓存，等类映射齐了再翻译描述符
        StringBuilder members = new StringBuilder();

        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("CLASS\t")) {
                String[] parts = line.split("\t", -1);
                if (parts.length >= 3) {
                    mappings.obfToIntermediaryClass.put(parts[1], parts[2]);
                    mappings.intermediaryToObfClass.put(parts[2], parts[1]);
                }
            } else if (line.startsWith("FIELD\t") || line.startsWith("METHOD\t")) {
                members.append(line).append('\n');
            }
        }

        // 第二遍：成员映射，键统一成 intermediary 空间
        for (String member : members.toString().split("\n")) {
            if (member.isEmpty()) {
                continue;
            }
            String[] parts = member.split("\t", -1);
            if (parts.length < 5) {
                continue;
            }

            boolean isField = parts[0].equals("FIELD");
            String obfOwner = parts[1];
            String obfDesc = parts[2];
            String obfName = parts[3];
            String intermediaryName = parts[4];

            String intOwner = mappings.obfToIntermediaryClass.getOrDefault(obfOwner, obfOwner);
            String intDesc = mappings.descToIntermediary(obfDesc);

            String key = intOwner + '.' + intermediaryName + ':' + intDesc;
            String reverseKey = obfOwner + '.' + obfName + ':' + obfDesc;

            if (isField) {
                mappings.fieldToObf.put(key, obfName);
                mappings.fieldToIntermediary.put(reverseKey, intermediaryName);
            } else {
                mappings.methodToObf.put(key, obfName);
                mappings.methodToIntermediary.put(reverseKey, intermediaryName);
            }
        }

        return mappings;
    }

    /**
     * 字段数
     *
     * @return 已解析的字段映射条数
     */
    public int fieldCount() {
        return fieldToObf.size();
    }

    /**
     * 方法数
     *
     * @return 已解析的方法映射条数
     */
    public int methodCount() {
        return methodToObf.size();
    }

    /**
     * 类数
     *
     * @return 已解析的类映射条数
     */
    public int classCount() {
        return intermediaryToObfClass.size();
    }

    /**
     * interoper: 类名 intermediary → 混淆
     *
     * @param intermediaryInternal 形如 net/minecraft/class_1297
     * @return 混淆内部名；无映射时返回 null
     */
    public String classToObf(String intermediaryInternal) {
        return intermediaryToObfClass.get(intermediaryInternal);
    }

    /**
     * 类名 混淆 → intermediary
     *
     * @param obfInternal 混淆内部名
     * @return intermediary 内部名；无映射时返回 null
     */
    public String classToIntermediary(String obfInternal) {
        return obfToIntermediaryClass.get(obfInternal);
    }

    /**
     * 字段名 intermediary → 混淆
     *
     * @param intOwner 所属类的 intermediary 内部名
     * @param intName  intermediary 字段名
     * @param intDesc  intermediary 描述符
     * @return 混淆字段名；无映射时返回 null
     */
    public String fieldToObf(String intOwner, String intName, String intDesc) {
        return fieldToObf.get(intOwner + '.' + intName + ':' + intDesc);
    }

    /**
     * 方法名 intermediary → 混淆
     *
     * @param intOwner 所属类的 intermediary 内部名
     * @param intName  intermediary 方法名
     * @param intDesc  intermediary 描述符
     * @return 混淆方法名；无映射时返回 null
     */
    public String methodToObf(String intOwner, String intName, String intDesc) {
        return methodToObf.get(intOwner + '.' + intName + ':' + intDesc);
    }

    /**
     * 字段名 混淆 → intermediary
     *
     * @param obfOwner 混淆所属类
     * @param obfName  混淆字段名
     * @param obfDesc  混淆描述符
     * @return intermediary 字段名；无映射时返回 null
     */
    public String fieldToIntermediary(String obfOwner, String obfName, String obfDesc) {
        return fieldToIntermediary.get(obfOwner + '.' + obfName + ':' + obfDesc);
    }

    /**
     * 方法名 混淆 → intermediary
     *
     * @param obfOwner 混淆所属类
     * @param obfName  混淆方法名
     * @param obfDesc  混淆描述符
     * @return intermediary 方法名；无映射时返回 null
     */
    public String methodToIntermediary(String obfOwner, String obfName, String obfDesc) {
        return methodToIntermediary.get(obfOwner + '.' + obfName + ':' + obfDesc);
    }

    /**
     * 把描述符里的类名从混淆空间翻到 intermediary 空间
     *
     * 例：(Lbjg;I)V → (Lnet/minecraft/class_1297;I)V
     *
     * @param obfDesc 混淆描述符
     * @return intermediary 描述符
     */
    public String descToIntermediary(String obfDesc) {
        return translateDescriptor(obfDesc, true);
    }

    // ------------------------------------------------------------------
    // NameMapper 实现：供 NewFogClassRemapper 调用
    // ------------------------------------------------------------------

    @Override
    public String mapClass(String internalName) {
        return intermediaryToObfClass.get(internalName);
    }

    @Override
    public String mapField(String ownerInternal, String name, String desc) {
        return fieldToObf(ownerInternal, name, desc);
    }

    @Override
    public String mapMethod(String ownerInternal, String name, String desc) {
        return methodToObf(ownerInternal, name, desc);
    }

    /**
     * 把描述符里的类名从 intermediary 空间翻到混淆空间
     *
     * 例：(Lnet/minecraft/class_1297;I)V → (Lbjg;I)V
     *
     * @param intDesc intermediary 描述符
     * @return 混淆描述符
     */
    public String descToObf(String intDesc) {
        return translateDescriptor(intDesc, false);
    }

    /**
     * 描述符翻译的公共实现
     *
     * 只处理 L...; 形式的类，数组前缀原样保留；无映射的类保持原样，
     * 避免把 JDK 类型也改写掉
     *
     * @param desc   输入描述符
     * @param toInt  true 表示混淆→intermediary，false 表示反向
     * @return 翻译后的描述符
     */
    private String translateDescriptor(String desc, boolean toInt) {
        if (desc == null || desc.isEmpty() || desc.indexOf('L') < 0) {
            return desc;
        }

        StringBuilder out = new StringBuilder(desc.length() + 16);
        int i = 0;
        while (i < desc.length()) {
            char c = desc.charAt(i);
            if (c != 'L') {
                out.append(c);
                i++;
                continue;
            }

            int semicolon = desc.indexOf(';', i);
            if (semicolon < 0) {
                out.append(desc, i, desc.length());
                break;
            }

            String name = desc.substring(i + 1, semicolon);
            String mapped = toInt ? obfToIntermediaryClass.get(name)
                                  : intermediaryToObfClass.get(name);
            out.append('L').append(mapped != null ? mapped : name).append(';');
            i = semicolon + 1;
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // 自检用的只读入口（同包内可见，不对外暴露）
    // ------------------------------------------------------------------

    /** intermediary 类名表；自检取样与 MappingResolver 反查共用 */
    public java.util.Map<String, String> classEntries() {
        return intermediaryToObfClass;
    }

    /** 字段对照表，自检取样用 */
    java.util.Map<String, String> fieldEntries() {
        return fieldToObf;
    }

    /** 方法对照表，自检取样用 */
    java.util.Map<String, String> methodEntries() {
        return methodToObf;
    }
}
