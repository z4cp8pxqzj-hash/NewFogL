package com.newfogl.loader.bootstrap.mapping;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * MojangSrgMappings - Mojang 官方类名 + SRG 成员名 到混淆名的对照表
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、B5 阶段（Forge 兼容层）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *
 * 职责：
 *   · 把 Forge / NeoForge 模组里的官方类名翻成混淆类名
 *   · 把 SRG 成员名（f_xxxxx_ / m_xxxxx_）连同官方描述符翻成混淆成员名
 *
 * 不负责：
 *   · 读取 class 文件（由 NewFogClassRemapper 负责）
 *   · 字节码改写（同上）
 *   · Fabric 的 intermediary 映射（由 IntermediaryMappings 负责）
 *
 * 依赖：
 *   · NameMapper - 实现它的三个翻译方法，供 NewFogClassRemapper 逐条目调用
 *
 * 被依赖：
 *   · GameBootstrap.mapperFor - 计划里 remap 为 mojang_srg 的房间用它
 *
 * 为什么需要：
 *   · Forge 1.20.1 的模组编译成"官方类名 + SRG 成员名"：
 *     net/minecraft/world/entity/Entity 与 m_20185_
 *   · 原版 jar 里是混淆名：bfj 与 a
 *   · 两者中间没有任何一层替我们翻译，只能自己建表
 *
 * 数据来源（两文件拼出来，都在安装产物里）：
 *   · libraries/de/oceanlabs/mcp/mcp_config/<版本>/mcp_config-<版本>.zip
 *     里的 config/joined.tsrg：混淆名 ↔ SRG 名（成员带混淆描述符）
 *   · libraries/net/minecraft/client/<版本>/client-<版本>-mappings.txt
 *     MCP 官方映射：官方名 ↔ 混淆名（成员描述符是官方名字空间）
 *
 * 拼接方式：
 *   · 先读 mappings.txt 建官方类名 → 混淆类名，作为描述符翻译依据
 *   · 再逐类拼接：官方成员（描述符翻成混淆空间）→ 用 (混淆类, 混淆成员名) 查 tsrg
 *     得到 SRG 名，最终登记 (官方类, SRG 名, 官方描述符) → 混淆成员名
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MojangSrgMappings implements NameMapper {

    /** mcp_config 在 libraries 下的位置 */
    private static final String MCP_CONFIG_DIR = "de/oceanlabs/mcp/mcp_config";
    /** Mojang 官方映射在 libraries 下的位置 */
    private static final String CLIENT_DIR = "net/minecraft/client";
    /** tsrg 在 mcp_config zip 里的位置 */
    private static final String TSRG_ENTRY = "config/joined.tsrg";
    /** 同一个 SRG 签名对上多个混淆名时的占位值：表示不唯一，不能翻 */
    private static final String AMBIGUOUS = "\u0000";

    /** 官方类名 → 混淆类名 */
    private final Map<String, String> officialToObfClass;
    /** 混淆类名 → 官方类名，Fabric 转换要用 */
    private final Map<String, String> obfToOfficialClass;
    /** tsrg 字段表：混淆类 + 空格 + 混淆成员名 → SRG 名 */
    private final Map<String, String> tsrgFieldByObf;
    /** tsrg 方法表：混淆类 + 空格 + 混淆成员名:混淆描述符 → SRG 名 */
    private final Map<String, String> tsrgMethodByObf;
    /** (官方类, SRG 字段名, 官方描述符) → 混淆字段名 */
    private final Map<String, String> fieldToObf;
    /** (官方类, SRG 方法名, 官方描述符) → 混淆方法名 */
    private final Map<String, String> methodToObf;
    /**
     * (SRG 字段名, 官方描述符) → 混淆字段名
     *
     * 兜底用：模组引用通过子类静态类型指向父类成员时，owner 对不上，
     * 但 SRG 名在继承链上是同一个，仍能翻对
     */
    private final Map<String, String> fieldBySignature;
    /** (SRG 方法名, 官方描述符) → 混淆方法名，作用同上 */
    private final Map<String, String> methodBySignature;
    /** (官方类, 官方方法名, 官方描述符) → SRG 方法名，运行期按官方名反射用 */
    private final Map<String, String> officialMethodToSrg;
    /** (官方方法名, 官方描述符) → SRG 方法名，owner 对不上时兜底 */
    private final Map<String, String> officialMethodBySignature;

    /** tsrg 里解析出的字段条数，用于算覆盖率 */
    private final int tsrgFieldCount;
    /** tsrg 里解析出的方法条数，用于算覆盖率 */
    private final int tsrgMethodCount;
    /** 拼接时尝试过的官方成员行数 */
    private final int joinAttempts;
    /** 拼接后真正拿到混淆名的成员行数 */
    private final int joinMatches;

    private MojangSrgMappings(Map<String, String> officialToObfClass,
                              Map<String, String> obfToOfficialClass,
                              Map<String, String> tsrgFieldByObf,
                              Map<String, String> tsrgMethodByObf,
                              Map<String, String> fieldToObf,
                              Map<String, String> methodToObf,
                              Map<String, String> fieldBySignature,
                              Map<String, String> methodBySignature,
                              Map<String, String> officialMethodToSrg,
                              Map<String, String> officialMethodBySignature,
                              int tsrgFieldCount,
                              int tsrgMethodCount,
                              int joinAttempts,
                              int joinMatches) {
        this.officialToObfClass = officialToObfClass;
        this.obfToOfficialClass = obfToOfficialClass;
        this.tsrgFieldByObf = tsrgFieldByObf;
        this.tsrgMethodByObf = tsrgMethodByObf;
        this.fieldToObf = fieldToObf;
        this.methodToObf = methodToObf;
        this.fieldBySignature = fieldBySignature;
        this.methodBySignature = methodBySignature;
        this.officialMethodToSrg = officialMethodToSrg;
        this.officialMethodBySignature = officialMethodBySignature;
        this.tsrgFieldCount = tsrgFieldCount;
        this.tsrgMethodCount = tsrgMethodCount;
        this.joinAttempts = joinAttempts;
        this.joinMatches = joinMatches;
    }

    // ------------------------------------------------------------------
    // 载入
    // ------------------------------------------------------------------

    /**
     * 从 libraries 目录载入映射表
     *
     * 文档依据：11 号文档 3.1 节（共享层与环境层）、B5 阶段（Forge 兼容层）
     *
     * @param librariesDir libraries 根目录
     * @return 映射表
     * @throws IOException 找不到数据文件或格式不认识
     */
    public static MojangSrgMappings load(Path librariesDir) throws IOException {
        if (librariesDir == null) {
            throw new IOException("libraries 目录为空");
        }

        Path config = find(librariesDir.resolve(MCP_CONFIG_DIR), "mcp_config-", ".zip");
        if (config == null) {
            throw new IOException("找不到 mcp_config（" + MCP_CONFIG_DIR + "）");
        }

        Path mappings = find(librariesDir.resolve(CLIENT_DIR), "client-", "-mappings.txt");
        if (mappings == null) {
            throw new IOException("找不到 client-*-mappings.txt（" + CLIENT_DIR + "）");
        }

        // 1. 先读 tsrg：混淆类 → (混淆成员名 + 混淆描述符) → SRG 名
        Map<String, String> srgField = new HashMap<>();
        Map<String, String> srgMethod = new HashMap<>();
        readTsrg(config, srgField, srgMethod);

        // 2. 官方映射第一遍：官方类名 → 混淆类名，同时建反向表
        Map<String, String> officialToObfClass = new HashMap<>();
        Map<String, String> obfToOfficialClass = new HashMap<>();
        readOfficialClasses(mappings, officialToObfClass, obfToOfficialClass);

        // 3. 官方映射第二遍：逐类拼接成员
        Map<String, String> fieldToObf = new HashMap<>();
        Map<String, String> methodToObf = new HashMap<>();
        Map<String, String> fieldBySignature = new HashMap<>();
        Map<String, String> methodBySignature = new HashMap<>();
        Map<String, String> officialMethodToSrg = new HashMap<>();
        Map<String, String> officialMethodBySignature = new HashMap<>();
        int[] joinStat = joinMembers(mappings, officialToObfClass, srgField, srgMethod,
                fieldToObf, methodToObf, fieldBySignature, methodBySignature,
                officialMethodToSrg, officialMethodBySignature);

        return new MojangSrgMappings(officialToObfClass, obfToOfficialClass,
                srgField, srgMethod,
                fieldToObf, methodToObf, fieldBySignature, methodBySignature,
                officialMethodToSrg, officialMethodBySignature,
                srgField.size(), srgMethod.size(), joinStat[0], joinStat[1]);
    }

    /**
     * 判断 SRG 映射数据是否齐备
     *
     * 文档依据：11 号文档 3.1 节（B5 阶段：Forge 兼容层映射）
     *
     * 只回答"该不该尝试载入"：没装 Forge / NeoForge 时返回 false，
     * 调用方据此跳过；数据存在但格式坏了会走 load 的异常，属于 L4。
     *
     * @param librariesDir libraries 根目录
     * @return 两个数据文件都存在返回 true
     */
    public static boolean isAvailable(Path librariesDir) {
        if (librariesDir == null) {
            return false;
        }
        return find(librariesDir.resolve(MCP_CONFIG_DIR), "mcp_config-", ".zip") != null
                && find(librariesDir.resolve(CLIENT_DIR), "client-", "-mappings.txt") != null;
    }

    /**
     * 在目录下按前后缀找一个文件
     *
     * @param root  根目录
     * @param prefix 文件名前缀
     * @param suffix 文件名后缀
     * @return 文件路径；找不到返回 null
     */
    private static Path find(Path root, String prefix, String suffix) {
        if (root == null || !Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 3)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(suffix);
                    })
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 读 tsrg2（obf / srg / id 三列）
     *
     * @param config      mcp_config zip
     * @param srgField    字段表：混淆类 + 空格 + 混淆成员名 → SRG 名
     * @param srgMethod   方法表：混淆类 + 空格 + 混淆成员名:混淆描述符 → SRG 名
     * @throws IOException 读取失败
     */
    private static void readTsrg(Path config,
                                 Map<String, String> srgField,
                                 Map<String, String> srgMethod) throws IOException {
        try (ZipFile zip = new ZipFile(config.toFile())) {
            ZipEntry entry = zip.getEntry(TSRG_ENTRY);
            if (entry == null) {
                throw new IOException("mcp_config 里没有 " + TSRG_ENTRY);
            }
            try (InputStream in = zip.getInputStream(entry);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {

                String header = reader.readLine();
                if (header == null || !header.startsWith("tsrg2")) {
                    throw new IOException("不是 tsrg2 格式: " + header);
                }

                String obfClass = null;
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        continue;
                    }
                    if (line.charAt(0) == '\t') {
                        // 两个 tab 的是方法参数映射，跳过
                        if (line.length() > 1 && line.charAt(1) == '\t') {
                            continue;
                        }
                        if (obfClass != null) {
                            readTsrgMember(obfClass, line.substring(1),
                                    srgField, srgMethod);
                        }
                        continue;
                    }
                    // 类行：混淆名 / SRG 名 / id，只取第一个字段
                    int space = line.indexOf(' ');
                    obfClass = space < 0 ? line : line.substring(0, space);
                }
            }
        }
    }

    /**
     * 读一行 tsrg 成员
     *
     * @param obfClass  所属混淆类
     * @param body      去掉前导 tab 的行
     * @param srgField  字段表
     * @param srgMethod 方法表
     */
    private static void readTsrgMember(String obfClass, String body,
                                       Map<String, String> srgField,
                                       Map<String, String> srgMethod) {
        String[] parts = body.split(" ");
        if (parts.length == 3) {
            // 字段：混淆名 SRG 名 id（没有描述符）
            srgField.put(obfClass + ' ' + parts[0], parts[1]);
        } else if (parts.length == 4) {
            // 方法：混淆名 混淆描述符 SRG 名 id
            srgMethod.put(obfClass + ' ' + parts[0] + ':' + parts[1], parts[2]);
        }
    }

    /**
     * 第一遍读官方映射的类行
     *
     * @param mappings   mappings.txt
     * @param officialToObf 输出：官方类名 → 混淆类名
     * @throws IOException 读取失败
     */
    private static void readOfficialClasses(Path mappings,
                                            Map<String, String> officialToObf,
                                            Map<String, String> obfToOfficial) throws IOException {
        try (BufferedReader reader = open(mappings)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!isClassLine(line)) {
                    continue;
                }
                int arrow = line.indexOf(" -> ");
                String official = line.substring(0, arrow).trim()
                        .replace('.', '/');
                if (!isMinecraftNamespace(official)) {
                    continue;
                }
                // 右边也要换成内部名：com.mojang.* 的混淆名本身带点
                // （com.mojang.blaze3d.platform.GlStateManager$a），
                // 不换会让反向表键成点分形式，和 tiny 给的斜杠形式对不上
                String obf = line.substring(arrow + 4, line.length() - 1).trim()
                        .replace('.', '/');
                officialToObf.put(official, obf);
                obfToOfficial.put(obf, official);
            }
        }
    }

    /**
     * 第二遍：把成员拼成 SRG → 混淆的对照
     *
     * @param mappings       mappings.txt
     * @param officialToObf  官方类 → 混淆类
     * @param srgField       tsrg 字段表
     * @param srgMethod      tsrg 方法表
     * @param fieldToObf     输出：字段对照（带 owner）
     * @param methodToObf    输出：方法对照（带 owner）
     * @param fieldBySignature  输出：字段对照（不带 owner）
     * @param methodBySignature 输出：方法对照（不带 owner）
     * @throws IOException 读取失败
     * @return 两元数组：{尝试拼接的成员行数, 成功拿到混淆名的行数}
     */
    private static int[] joinMembers(Path mappings,
                                    Map<String, String> officialToObf,
                                    Map<String, String> srgField,
                                    Map<String, String> srgMethod,
                                    Map<String, String> fieldToObf,
                                    Map<String, String> methodToObf,
                                    Map<String, String> fieldBySignature,
                                    Map<String, String> methodBySignature,
                                    Map<String, String> officialMethodToSrg,
                                    Map<String, String> officialMethodBySignature) throws IOException {
        try (BufferedReader reader = open(mappings)) {
            String officialClass = null;
            String obfClass = null;
            int attempts = 0;
            int matches = 0;

            String line;
            while ((line = reader.readLine()) != null) {
                if (isClassLine(line)) {
                    int arrow = line.indexOf(" -> ");
                    officialClass = line.substring(0, arrow).trim()
                            .replace('.', '/');
                    obfClass = line.substring(arrow + 4, line.length() - 1).trim();
                    if (!isMinecraftNamespace(officialClass)) {
                        officialClass = null;
                        obfClass = null;
                    }
                    continue;
                }
                if (officialClass == null) {
                    continue;
                }

                Member member = parseMember(line);
                if (member == null) {
                    continue;
                }
                attempts++;

                if (member.method) {
                    String obfDesc = descToObf(member.desc, officialToObf);
                    String srg = srgMethod.get(obfClass + ' ' + member.obfName
                            + ':' + obfDesc);
                    if (srg != null) {
                        methodToObf.put(officialClass + '.' + srg + ':' + member.desc,
                                member.obfName);
                        putUnique(methodBySignature, srg + ':' + member.desc,
                                member.obfName);
                        // 运行期按官方名反射（例如 Bootstrap.bootStrap）需要正向表
                        officialMethodToSrg.put(officialClass + '.' + member.officialName
                                + ':' + member.desc, srg);
                        putUnique(officialMethodBySignature,
                                member.officialName + ':' + member.desc, srg);
                        matches++;
                    }
                } else {
                    String srg = srgField.get(obfClass + ' ' + member.obfName);
                    if (srg != null) {
                        fieldToObf.put(officialClass + '.' + srg + ':' + member.desc,
                                member.obfName);
                        putUnique(fieldBySignature, srg + ':' + member.desc,
                                member.obfName);
                        matches++;
                    }
                }
            }

            return new int[]{attempts, matches};
        }
    }

    /**
     * 登记一条不带 owner 的对照，冲突时标记为不唯一
     *
     * @param map   对照表
     * @param key   键
     * @param value 混淆名
     */
    private static void putUnique(Map<String, String> map, String key, String value) {
        String existing = map.get(key);
        if (existing == null) {
            map.put(key, value);
        } else if (!existing.equals(value)) {
            map.put(key, AMBIGUOUS);
        }
    }

    /**
     * 取兜底对照结果
     *
     * @param value 表里的值
     * @return 可用时返回混淆名；缺失或不唯一返回 null
     */
    private static String usable(String value) {
        return value == null || AMBIGUOUS.equals(value) ? null : value;
    }

    /**
     * 一条成员记录
     */
    private static final class Member {
        final String obfName;
        final String officialName;
        final String desc;
        final boolean method;

        Member(String obfName, String officialName, String desc, boolean method) {
            this.obfName = obfName;
            this.officialName = officialName;
            this.desc = desc;
            this.method = method;
        }
    }

    /**
     * 解析官方映射里的一行成员
     *
     * 两种形态：
     *   · 字段：org.slf4j.Logger LOGGER -> b
     *   · 方法：171:261:void &lt;init&gt;(net.minecraft.world.entity.EntityType,...) -> &lt;init&gt;
     *
     * 构造器与静态初始化块不参与映射，直接忽略
     *
     * @param line 原始行
     * @return 成员记录；不是成员行或不需要映射时返回 null
     */
    private static Member parseMember(String line) {
        if (line.isEmpty() || !Character.isWhitespace(line.charAt(0))) {
            return null;
        }

        String body = line.trim();
        int arrow = body.lastIndexOf(" -> ");
        if (arrow < 0) {
            return null;
        }
        String left = body.substring(0, arrow).trim();
        String obfName = body.substring(arrow + 4).trim();
        if (obfName.isEmpty()) {
            return null;
        }

        int paren = left.indexOf('(');
        if (paren >= 0) {
            // 方法：先切掉参数表，再去掉两段行号，最后拆返回类型与名字
            String head = left.substring(0, paren).trim();
            int firstColon = head.indexOf(':');
            int secondColon = firstColon < 0 ? -1 : head.indexOf(':', firstColon + 1);
            String signature = secondColon < 0
                    ? head : head.substring(secondColon + 1).trim();

            int space = signature.lastIndexOf(' ');
            if (space < 0) {
                return null;
            }
            String returnType = signature.substring(0, space).trim();
            String name = signature.substring(space + 1).trim();
            if (name.equals("<init>") || name.equals("<clinit>")) {
                return null;
            }

            String args = left.substring(paren + 1, left.lastIndexOf(')'));
            return new Member(obfName, name,
                    "(" + argsToDesc(args) + ")" + typeToDesc(returnType), true);
        }

        // 字段：类型 名字
        int space = left.lastIndexOf(' ');
        if (space < 0) {
            return null;
        }
        String type = left.substring(0, space).trim();
        String name = left.substring(space + 1).trim();
        return new Member(obfName, name, typeToDesc(type), false);
    }

    /**
     * 判断是不是类行
     *
     * @param line 原始行
     * @return 类行返回 true
     */
    private static boolean isClassLine(String line) {
        return line != null && !line.isEmpty()
                && !Character.isWhitespace(line.charAt(0))
                && line.endsWith(":")
                && line.contains(" -> ");
    }

    /**
     * 是否属于需要翻译的命名空间
     *
     * @param internalName 内部名
     * @return 原生 Minecraft 或 Mojang 库返回 true
     */
    private static boolean isMinecraftNamespace(String internalName) {
        return internalName.startsWith("net/minecraft/")
                || internalName.startsWith("com/mojang/");
    }

    /**
     * 打开 mappings.txt
     *
     * @param path 文件
     * @return 读取器
     * @throws IOException 打开失败
     */
    private static BufferedReader open(Path path) throws IOException {
        return new BufferedReader(new InputStreamReader(
                Files.newInputStream(path), StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------
    // 描述符处理
    // ------------------------------------------------------------------

    /**
     * 逗号分隔的参数类型转 JVM 描述符
     *
     * @param args 形如 net.minecraft.world.level.Level,float
     * @return 形如 Ljava/lang/Object;I 的描述符片段的参数部分
     */
    private static String argsToDesc(String args) {
        String trimmed = args.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String arg : trimmed.split(",")) {
            sb.append(typeToDesc(arg.trim()));
        }
        return sb.toString();
    }

    /**
     * Java 源码类型转 JVM 描述符
     *
     * @param type 形如 void / int / java.util.UUID / net.minecraft.world.entity.Entity[]
     * @return 描述符
     */
    private static String typeToDesc(String type) {
        if (type.endsWith("[]")) {
            return "[" + typeToDesc(type.substring(0, type.length() - 2));
        }
        switch (type) {
            case "void":    return "V";
            case "boolean": return "Z";
            case "byte":    return "B";
            case "char":    return "C";
            case "short":   return "S";
            case "int":     return "I";
            case "long":    return "J";
            case "float":   return "F";
            case "double":  return "D";
            default:
                return "L" + type.replace('.', '/') + ";";
        }
    }

    /**
     * 把官方描述符里的类名翻成混淆名
     *
     * @param desc          官方描述符
     * @param officialToObf 官方类 → 混淆类
     * @return 混淆描述符
     */
    static String descToObf(String desc, Map<String, String> officialToObf) {
        if (desc.indexOf('L') < 0) {
            return desc;
        }
        StringBuilder sb = new StringBuilder(desc.length());
        int i = 0;
        while (i < desc.length()) {
            char c = desc.charAt(i);
            if (c != 'L') {
                sb.append(c);
                i++;
                continue;
            }
            int end = desc.indexOf(';', i);
            if (end < 0) {
                sb.append(desc, i, desc.length());
                break;
            }
            String name = desc.substring(i + 1, end);
            String mapped = officialToObf.get(name);
            sb.append('L').append(mapped == null ? name : mapped);
            i = end;
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 统计
    // ------------------------------------------------------------------

    /** 已解析的类映射数 */
    public int classCount() {
        return officialToObfClass.size();
    }

    /** 已解析的字段映射数 */
    public int fieldCount() {
        return fieldToObf.size();
    }

    /** 已解析的方法映射数 */
    public int methodCount() {
        return methodToObf.size();
    }

    /** tsrg 里解析出的字段条数，覆盖率的分母参照 */
    public int tsrgFieldCount() {
        return tsrgFieldCount;
    }

    /** tsrg 里解析出的方法条数，覆盖率的分母参照 */
    public int tsrgMethodCount() {
        return tsrgMethodCount;
    }

    /** 拼接时尝试过的官方成员行数 */
    public int joinAttempts() {
        return joinAttempts;
    }

    /** 拼接成功拿到混淆名的行数 */
    public int joinMatches() {
        return joinMatches;
    }

    /**
     * 拼接覆盖率
     *
     * @return 0~1；没有尝试过任何行时返回 0
     */
    public double joinCoverage() {
        return joinAttempts == 0 ? 0.0 : (double) joinMatches / joinAttempts;
    }

    // ------------------------------------------------------------------
    // 反向查询（Fabric → 官方 + SRG 的转换要用）
    // ------------------------------------------------------------------

    /**
     * 类名：混淆 → 官方
     *
     * @param obfClass 混淆内部名
     * @return 官方内部名；无映射返回 null
     */
    public String officialClassOfObf(String obfClass) {
        return obfToOfficialClass.get(obfClass);
    }

    /**
     * 字段名：混淆 → SRG
     *
     * @param obfClass 混淆所属类
     * @param obfName  混淆字段名
     * @return SRG 字段名；无映射返回 null
     */
    public String srgFieldOfObf(String obfClass, String obfName) {
        return tsrgFieldByObf.get(obfClass + ' ' + obfName);
    }

    /**
     * 方法名：混淆 → SRG
     *
     * @param obfClass 混淆所属类
     * @param obfName  混淆方法名
     * @param obfDesc  混淆描述符
     * @return SRG 方法名；无映射返回 null
     */
    public String srgMethodOfObf(String obfClass, String obfName, String obfDesc) {
        return tsrgMethodByObf.get(obfClass + ' ' + obfName + ':' + obfDesc);
    }

    /**
     * 方法名：官方名 → SRG
     *
     * 文档依据：11 号文档 3.8 节（SRG 基座下的运行期反射）
     *
     * 用途：SRG 基座里原版类只有官方类名，成员名却是 SRG，
     * 需要按官方名反射调用时（例如 Bootstrap.bootStrap、Minecraft.stop），
     * 必须先换到 SRG 名才能 getDeclaredMethod。
     *
     * @param officialOwner 官方所属类（内部名）
     * @param officialName  官方方法名
     * @param officialDesc  官方描述符
     * @return SRG 方法名；无映射返回 null
     */
    public String srgMethodOfOfficial(String officialOwner, String officialName,
                                      String officialDesc) {
        String mapped = officialMethodToSrg.get(
                officialOwner + '.' + officialName + ':' + officialDesc);
        if (mapped != null) {
            return mapped;
        }
        return usable(officialMethodBySignature.get(officialName + ':' + officialDesc));
    }

    /**
     * 描述符：混淆 → 官方
     *
     * 说明：复用 descToObf 的替换逻辑，只是换成反向的类映射表
     *
     * @param obfDesc 混淆描述符
     * @return 官方描述符
     */
    public String officialDescOfObf(String obfDesc) {
        return descToObf(obfDesc, obfToOfficialClass);
    }

    // ------------------------------------------------------------------
    // 自检用的只读入口（同包内可见，不对外暴露）
    // ------------------------------------------------------------------

    /**
     * 官方类 → 混淆类
     *
     * @return 只读用途的映射表
     */
    Map<String, String> classEntries() {
        return officialToObfClass;
    }

    /** 方法对照表，自检取样用 */
    Map<String, String> methodEntries() {
        return methodToObf;
    }

    /** 字段对照表，自检取样用 */
    Map<String, String> fieldEntries() {
        return fieldToObf;
    }

    // ------------------------------------------------------------------
    // NameMapper 实现
    // ------------------------------------------------------------------

    /**
     * 类名：官方名 → 混淆名
     *
     * @param internalName 官方内部名
     * @return 混淆内部名；无映射时返回 null
     */
    @Override
    public String mapClass(String internalName) {
        return officialToObfClass.get(internalName);
    }

    /**
     * 字段名：SRG 名 → 混淆名
     *
     * @param ownerInternal 官方所属类
     * @param name          SRG 字段名
     * @param desc          官方描述符
     * @return 混淆字段名；无映射时返回 null
     */
    @Override
    public String mapField(String ownerInternal, String name, String desc) {
        String mapped = fieldToObf.get(ownerInternal + '.' + name + ':' + desc);
        if (mapped != null) {
            return mapped;
        }
        // owner 对不上时（被子类静态类型引用），按 SRG 签名兜底
        return usable(fieldBySignature.get(name + ':' + desc));
    }

    /**
     * 方法名：SRG 名 → 混淆名
     *
     * @param ownerInternal 官方所属类
     * @param name          SRG 方法名
     * @param desc          官方描述符
     * @return 混淆方法名；无映射时返回 null
     */
    @Override
    public String mapMethod(String ownerInternal, String name, String desc) {
        String mapped = methodToObf.get(ownerInternal + '.' + name + ':' + desc);
        if (mapped != null) {
            return mapped;
        }
        return usable(methodBySignature.get(name + ':' + desc));
    }
}
