package com.newfogl.loader.bootstrap.mapping;

import java.io.IOException;
import java.nio.file.Path;

/**
 * IntermediaryToOfficialMappings - Fabric 名 到 官方名 + SRG 的对照表
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、B6 阶段（统一运行时命名空间）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *
 * 职责：
 *   · 把 Fabric 模组里的 intermediary 类名、成员名、描述符翻成"官方类名 + SRG 成员名"
 *   · 也就是把 Fabric 模组送进 Forge 原生运行时命名空间
 *
 * 不负责：
 *   · 读取 class 文件与改写字节码（由 NewFogClassRemapper 负责）
 *   · 读取中间的两张表（由 IntermediaryMappings 与 MojangSrgMappings 负责）
 *   · mixin refmap 的重生成（后续阶段单独处理）
 *
 * 依赖：
 *   · IntermediaryMappings - intermediary ↔ 混淆
 *   · MojangSrgMappings    - 官方 ↔ 混淆，以及混淆成员 → SRG
 *
 * 被依赖：
 *   · 部署期的 Fabric 模组转换器
 *
 * 为什么需要：
 *   · 项目定下"官方 + SRG"作为唯一运行时命名空间（Forge 的原生运行时）
 *   · Forge / NeoForge 模组在这个空间里零转换；Fabric 模组必须一次性转进来
 *   · 转换发生在部署期，运行时不翻译：模组落盘后就是官方名，加载器只管装载
 *
 * 链路：
 *   · 类：intermediary --(tiny)--> 混淆 --(mappings.txt)--> 官方
 *   · 成员：intermediary --(tiny)--> 混淆成员名 --(tsrg)--> SRG 名
 *   · 描述符：intermediary 描述符 --(tiny)--> 混淆描述符 --(mappings.txt)--> 官方描述符
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class IntermediaryToOfficialMappings implements NameMapper {

    private final IntermediaryMappings intermediary;
    private final MojangSrgMappings srg;

    /**
     * (intermediary 成员名 + 官方描述符) → SRG 名；空串表示同名对应多个 SRG 名。
     * M05-003 修复：并行能力开启后这些惰性缓存会被多线程首访，
     * 加 volatile 保证引用发布的可见性，构建段持同一把锁互斥
     */
    private volatile java.util.Map<String, String> fieldSignatureCache;
    private volatile java.util.Map<String, String> methodSignatureCache;

    /** 官方类名 → intermediary 类名；refmap 已用官方 owner 时反查用 */
    private volatile java.util.Map<String, String> intermediaryByOfficial;

    private IntermediaryToOfficialMappings(IntermediaryMappings intermediary,
                                           MojangSrgMappings srg) {
        this.intermediary = intermediary;
        this.srg = srg;
    }

    /**
     * 用已载入的两张表建转换链
     *
     * @param intermediary intermediary 映射
     * @param srg          官方名 + SRG 映射
     * @return 转换链
     */
    public static IntermediaryToOfficialMappings of(IntermediaryMappings intermediary,
                                                    MojangSrgMappings srg) {
        return new IntermediaryToOfficialMappings(intermediary, srg);
    }

    /**
     * 官方方法名 → SRG 方法名
     *
     * 只用于运行期需要按官方名反射调用原版方法的少数场景（例如
     * Bootstrap.bootStrap）。先沿 tiny 的 official → intermediary
     * 反查成员名，再走 intermediary → SRG 的现有链。
     *
     * @param officialOwner 官方内部类名
     * @param officialName  官方方法名
     * @param officialDesc  官方描述符
     * @return SRG 方法名；无映射返回 null
     */
    public String srgMethodOfOfficial(String officialOwner, String officialName,
                                      String officialDesc) {
        // tiny 的第一命名空间是混淆名，从官方名反查不到 intermediary；
        // 正向表由 MojangSrgMappings 在拼接成员时直接建立
        return srg.srgMethodOfOfficial(officialOwner, officialName, officialDesc);
    }

    /**
     * 载入转换链
     *
     * @param intermediaryJar Fabric 的 intermediary jar
     * @param librariesDir     libraries 目录（提供 mcp_config 与官方映射）
     * @return 对照表
     * @throws IOException 任一数据文件缺失或格式不对
     */
    public static IntermediaryToOfficialMappings load(Path intermediaryJar,
                                                      Path librariesDir) throws IOException {
        if (intermediaryJar == null || !java.nio.file.Files.isRegularFile(intermediaryJar)) {
            throw new IOException("找不到 intermediary jar: " + intermediaryJar);
        }
        return new IntermediaryToOfficialMappings(
                IntermediaryMappings.load(intermediaryJar),
                MojangSrgMappings.load(librariesDir));
    }

    @Override
    public String mapClass(String internalName) {
        String obf = intermediary.classToObf(internalName);
        if (obf == null) {
            // tiny 不收录没有改名的类（例如 net/minecraft/server/MinecraftServer），
            // 这类名字在两边是同一个，原样返回
            return isOfficialLooking(internalName) ? internalName : null;
        }
        String official = srg.officialClassOfObf(obf);
        return official != null ? official : obf;
    }

    /**
     * 类名：intermediary → 混淆
     *
     * 只给诊断用：调用方据此区分"tiny 表里没有这个类"和
     * "tiny 有类名、但官方映射里查不到对应名字"两种未解析原因。
     *
     * @param internalName intermediary 内部名
     * @return 混淆内部名；tiny 表里没有返回 null
     */
    public String obfClassOf(String internalName) {
        return intermediary.classToObf(internalName);
    }

    @Override
    public String mapField(String ownerInternal, String name, String desc) {
        String obfOwner = intermediary.classToObf(ownerInternal);
        if (obfOwner == null) {
            if (!isOfficialLooking(ownerInternal)) {
                return null;
            }
            obfOwner = ownerInternal;
        }
        String obfName = intermediary.fieldToObf(ownerInternal, name, desc);
        return obfName == null ? null : srg.srgFieldOfObf(obfOwner, obfName);
    }

    @Override
    public String mapMethod(String ownerInternal, String name, String desc) {
        String obfOwner = intermediary.classToObf(ownerInternal);
        if (obfOwner == null) {
            if (!isOfficialLooking(ownerInternal)) {
                return null;
            }
            obfOwner = ownerInternal;
        }
        String obfName = intermediary.methodToObf(ownerInternal, name, desc);
        if (obfName == null) {
            return null;
        }
        // tsrg 的方法表按混淆描述符建键，先把 intermediary 描述符翻过去
        return srg.srgMethodOfObf(obfOwner, obfName, intermediary.descToObf(desc));
    }

    /**
     * 判断名字是否看起来就是官方名
     *
     * intermediary 名同样以 net/minecraft/ 开头，但一定含 class_ 段；
     * 官方名与原版未改名类不含。
     *
     * @param internalName 内部名
     * @return 像官方名返回 true
     */
    private static boolean isOfficialLooking(String internalName) {
        if (internalName == null) {
            return false;
        }
        if (!internalName.startsWith("net/minecraft/")
                && !internalName.startsWith("com/mojang/")) {
            return false;
        }
        return !internalName.contains("class_");
    }

    /**
     * 描述符：intermediary → 官方
     *
     * @param intDesc intermediary 描述符
     * @return 官方描述符
     */
    public String officialDescOfIntermediary(String intDesc) {
        return srg.officialDescOfObf(intermediary.descToObf(intDesc));
    }

    /**
     * 官方类名反查 intermediary 类名
     *
     * refmap 里有些条目已经是官方 owner（例如服务端类），成员名却仍是
     * method_xxx；只有换回 intermediary owner 才能走正常的成员映射链。
     *
     * @param officialClass 官方内部名
     * @return intermediary 内部名；查不到返回 null
     */
    public String intermediaryClassOfOfficial(String officialClass) {
        if (intermediaryByOfficial == null) {
            // M05-003：多线程并行首访时，同一把锁内建表并发布，
            // 避免两线程各建一份互相覆盖或读到半初始化 HashMap
            synchronized (this) {
                if (intermediaryByOfficial == null) {
                    java.util.Map<String, String> reverse = new java.util.HashMap<>();
                    for (java.util.Map.Entry<String, String> entry
                            : intermediary.classEntries().entrySet()) {
                        String official = mapClass(entry.getKey());
                        if (official != null) {
                            // 同一个官方类只保留一个 intermediary 名
                            reverse.putIfAbsent(official, entry.getKey());
                        }
                    }
                    intermediaryByOfficial = reverse;
                }
            }
        }
        String intName = intermediaryByOfficial.get(officialClass);
        if (intName == null && isOfficialLooking(officialClass)) {
            // 未改名类不在 tiny 表里，intermediary 名与官方名相同
            intName = officialClass;
        }
        return intName;
    }

    /**
     * 已经知道官方 owner 时映射方法名
     *
     * @param officialOwner 官方内部名
     * @param name          intermediary 成员名
     * @param desc          intermediary 描述符
     * @return SRG 名；查不到返回 null
     */
    public String mapMethodOfOfficialOwner(String officialOwner, String name, String desc) {
        String intOwner = intermediaryClassOfOfficial(officialOwner);
        return intOwner == null ? null : mapMethod(intOwner, name, desc);
    }

    /**
     * 已经知道官方 owner 时映射字段名
     *
     * @param officialOwner 官方内部名
     * @param name          intermediary 成员名
     * @param desc          intermediary 描述符
     * @return SRG 名；查不到返回 null
     */
    public String mapFieldOfOfficialOwner(String officialOwner, String name, String desc) {
        String intOwner = intermediaryClassOfOfficial(officialOwner);
        return intOwner == null ? null : mapField(intOwner, name, desc);
    }

    /**
     * 字段的签名对照：intermediary 成员名 + 官方描述符 → SRG 名
     *
     * refmap 与部分 accesswidener 行不带 owner，只能按签名反查。
     * 同一个签名对应多个 SRG 名时值写成空串，调用方据此拒绝而不是猜。
     *
     * @return 只读对照表
     */
    public java.util.Map<String, String> fieldSrgBySignature() {
        if (fieldSignatureCache == null) {
            // M05-003：同 intermediaryClassOfOfficial，锁内一次性建表
            synchronized (this) {
                if (fieldSignatureCache == null) {
                    fieldSignatureCache = buildSignatureCache(intermediary.fieldEntries(), false);
                }
            }
        }
        return java.util.Collections.unmodifiableMap(fieldSignatureCache);
    }

    /**
     * 方法的签名对照，作用同上
     *
     * @return 只读对照表
     */
    public java.util.Map<String, String> methodSrgBySignature() {
        if (methodSignatureCache == null) {
            // M05-003：同上
            synchronized (this) {
                if (methodSignatureCache == null) {
                    methodSignatureCache = buildSignatureCache(intermediary.methodEntries(), true);
                }
            }
        }
        return java.util.Collections.unmodifiableMap(methodSignatureCache);
    }

    /**
     * 建签名对照表
     *
     * @param entries intermediary 键表，键形如 owner.name:desc
     * @param isMethod true 处理方法，false 处理字段
     * @return 签名 → SRG 名
     */
    private java.util.Map<String, String> buildSignatureCache(
            java.util.Map<String, String> entries, boolean isMethod) {
        java.util.Map<String, String> cache = new java.util.HashMap<>();
        for (String key : entries.keySet()) {
            String[] parts = splitKey(key);
            if (parts == null) {
                continue;
            }
            String srgName = isMethod
                    ? mapMethod(parts[0], parts[1], parts[2])
                    : mapField(parts[0], parts[1], parts[2]);
            if (srgName == null) {
                continue;
            }

            String signature = parts[1] + ':' + officialDescOfIntermediary(parts[2]);
            String existing = cache.get(signature);
            if (existing == null) {
                cache.put(signature, srgName);
            } else if (!existing.equals(srgName)) {
                cache.put(signature, "");
            }
        }
        return cache;
    }

    /**
     * 把 owner.name:desc 拆成三段
     *
     * @param key 键
     * @return {owner, name, desc}；格式不对返回 null
     */
    private static String[] splitKey(String key) {
        if (key == null) {
            return null;
        }
        int colon = key.lastIndexOf(':');
        if (colon < 0) {
            return null;
        }
        int dot = key.lastIndexOf('.', colon);
        if (dot < 0) {
            return null;
        }
        return new String[]{
                key.substring(0, dot),
                key.substring(dot + 1, colon),
                key.substring(colon + 1)
        };
    }

    // ------------------------------------------------------------------
    // 规模统计
    // ------------------------------------------------------------------

    /** intermediary 类映射条数 */
    public int classCount() {
        return intermediary.classCount();
    }

    /** 字段映射条数 */
    public int fieldCount() {
        return intermediary.fieldCount();
    }

    /** 方法映射条数 */
    public int methodCount() {
        return intermediary.methodCount();
    }

    // ------------------------------------------------------------------
    // 自检用的只读入口（同包内可见，不对外暴露）
    // ------------------------------------------------------------------

    /** intermediary 类名表，自检取样用 */
    java.util.Map<String, String> classEntries() {
        return intermediary.classEntries();
    }

    /** 字段对照表，自检取样用 */
    java.util.Map<String, String> fieldEntries() {
        return intermediary.fieldEntries();
    }

    /** 方法对照表，自检取样用 */
    java.util.Map<String, String> methodEntries() {
        return intermediary.methodEntries();
    }
}
