package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;

import java.util.List;
import java.util.Map;

/**
 * NamespaceMapper - 命名空间统一与 refmap / accesswidener 重映射
 *
 * 文档依据：11 号文档 3.3 节（目标名统一）、3.8 节（命名空间统一）
 *
 * 职责：
 *   · 把 Fabric 模组的 intermediary 目标统一到 SRG（Forge 的运行期命名空间）
 *   · 改写 refmap.json 里的成员名与描述符
 *   · 改写 .accesswidener 里的类、成员与描述符
 *
 * 不负责：
 *   · 改写 class 字节码（由 bootstrap\mapping\NewFogClassRemapper 负责）
 *   · 拆装 jar（由 launcher\PreTransformStage 负责）
 *   · 审批裁决（由 ApprovalEngine 负责）
 *
 * 依赖：
 *   · IntermediaryToOfficialMappings - intermediary → 官方名 + SRG 的翻译链
 *   · ClassHierarchy                - 可选；AW 目标声明在父类或接口时回溯声明类
 *
 * 被依赖：
 *   · PreTransformStage - 预转换时逐条目调用
 *
 * 为什么统一到 SRG：
 *   · 文档 3.8 节：Forge 与 NeoForge 运行期本来就是 SRG，只有 Fabric 是 intermediary
 *   · 统一到 SRG 之后，Forge / NeoForge 模组零转换，只有 Fabric 模组需要转一次
 *   · 转换发生在预检阶段，运行期不再持有任何映射表
 *
 * accesswidener 的两种命中方式：
 *   · 直接命中：目标类 + 成员名在映射链里能查到
 *   · 父链回退：目标声明在父类或接口上，先按签名取 SRG 名，
 *     再按 JVMS 5.4.3.2 / 5.4.3.3 的顺序用类层级确认声明类
 *
 * 无法解析的目标一律保持原样并计数，由调用方按文档 3.3 节"解析不出来的目标
 * 直接拒绝该条请求"处理，不做猜测性替换。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NamespaceMapper {

    /** refmap 值里的成员名前缀 */
    private static final String METHOD_PREFIX = "method_";
    private static final String FIELD_PREFIX = "field_";

    private final IntermediaryToOfficialMappings chain;

    /** 基线类层级，按 SRG 名建表；为空时不做父链回退 */
    private final Map<String, ClassHierarchy.Node> hierarchy;

    /** (成员名:官方描述符) → SRG 名，refmap 没有 owner 时按签名兜底 */
    private final Map<String, String> fieldBySignature;
    private final Map<String, String> methodBySignature;

    /**
     * 不带类层级：解析不到的目标一律按未解析处理（旧行为）
     *
     * @param chain intermediary → 官方名 + SRG 的翻译链
     */
    public NamespaceMapper(IntermediaryToOfficialMappings chain) {
        this(chain, null);
    }

    /**
     * @param chain     intermediary → 官方名 + SRG 的翻译链
     * @param hierarchy 基线类层级，可为空；非空时启用父链回退
     */
    public NamespaceMapper(IntermediaryToOfficialMappings chain,
                           Map<String, ClassHierarchy.Node> hierarchy) {
        this.chain = chain;
        this.hierarchy = hierarchy;
        // 签名表由映射链自己建，那里才拿得到 owner，避免在文本改写层重复拆键
        this.fieldBySignature = chain.fieldSrgBySignature();
        this.methodBySignature = chain.methodSrgBySignature();
    }

    /**
     * 类名：intermediary → 官方
     *
     * @param intermediaryClass intermediary 内部名
     * @return 官方内部名；无映射返回 null
     */
    public String mapClass(String intermediaryClass) {
        return chain.mapClass(intermediaryClass);
    }

    /**
     * 描述符：intermediary → 官方
     *
     * @param intermediaryDesc intermediary 描述符
     * @return 官方描述符
     */
    public String mapDescriptor(String intermediaryDesc) {
        return chain.officialDescOfIntermediary(intermediaryDesc);
    }

    /**
     * 按签名查成员：refmap 里没有 owner，只能按 名字 + 描述符 反查
     *
     * @param name    intermediary 成员名
     * @param isField true 查字段，false 查方法
     * @param desc    intermediary 描述符
     * @return SRG 成员名；查不到或不唯一返回 null
     */
    public String memberBySignature(String name, boolean isField, String desc) {
        String key = name + ':' + mapDescriptor(desc);
        String value = isField ? fieldBySignature.get(key) : methodBySignature.get(key);
        if (value == null || value.isEmpty()) {
            return null;
        }
        return value;
    }

    // ------------------------------------------------------------------
    // refmap 重映射
    // ------------------------------------------------------------------

    /**
     * 改写 refmap 文本
     *
     * refmap 的每个值形如 "成员名:描述符"，键是 mixin 自己的成员名，不含目标类，
     * 所以这里按签名兜底查表；查不到的保留原样并计入 unresolved。
     *
     * @param json    原始 refmap 文本
     * @param stat    输出统计：[0] 改写条数，[1] 未解析条数
     * @param samples 未解析样例收集器，可为空
     * @return 改写后的文本
     */
    public String rewriteRefmap(String json, int[] stat, List<String> samples) {
        if (json == null || json.isEmpty()) {
            return json;
        }

        StringBuilder out = new StringBuilder(json.length() + 128);
        int i = 0;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c != '"') {
                out.append(c);
                i++;
                continue;
            }

            int end = findStringEnd(json, i + 1);
            if (end < 0) {
                out.append(json, i, json.length());
                break;
            }

            String body = json.substring(i + 1, end);
            if (isJsonKey(json, end + 1)) {
                // 键不是映射目标；refmap 顶层的 "named:intermediary" 这类键也带冒号，
                // 一并按原样保留，避免把结构写坏
                out.append('"').append(body).append('"');
            } else if (body.indexOf(':') > 0) {
                int colon = body.indexOf(':');
                String name = body.substring(0, colon);
                String desc = body.substring(colon + 1);
                out.append('"')
                        .append(rewriteRefmapValue(name, desc, stat, samples))
                        .append('"');
            } else if (body.startsWith("L") && body.indexOf(';') > 0
                    && body.indexOf('(') > 0) {
                // mappings 段的常见形态：Lowner;method(desc)ret，没有冒号
                out.append('"')
                        .append(rewriteRefmapMember(body, stat, samples))
                        .append('"');
            } else if (isMemberDescriptor(body)) {
                // 另一种常见形态：method_123(desc)ret，没有 owner 也没有冒号，
                // 只能按 名字 + 描述符 的签名反查 SRG 名
                out.append('"')
                        .append(rewriteRefmapDescriptor(body, stat, samples))
                        .append('"');
            } else if (body.startsWith("(")) {
                // 构造器专用条目的值只有描述符，例如 (Ljava/util/List;)V，
                // 没有成员名也没有 owner，只需要把描述符里的类名翻掉
                stat[0]++;
                out.append('"').append(mapDescriptor(body)).append('"');
            } else if (looksLikeClassName(body)) {
                // 少数 refmap 直接映射类名，例如 EntityTracker 这种 targets 条目
                String mapped = isOfficialClass(body) ? body : mapOwner(body);
                if (mapped != null) {
                    stat[0]++;
                    out.append('"').append(mapped).append('"');
                } else {
                    stat[1]++;
                    addSample(samples, body, "类名无映射");
                    out.append('"').append(body).append('"');
                }
            } else {
                out.append('"').append(body).append('"');
            }
            i = end + 1;
        }
        return out.toString();
    }

    /**
     * 判断当前位置的字符串是不是 JSON 键
     *
     * @param json  JSON 文本
     * @param after 字符串结束引号之后的下标
     * @return 后面紧跟冒号时返回 true
     */
    private static boolean isJsonKey(String json, int after) {
        int i = after;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        return i < json.length() && json.charAt(i) == ':';
    }

    /**
     * 判断 refmap 值是不是不带 owner 的成员描述符
     *
     * 形态：method_123(...)ret 或 field_456 或 &lt;init&gt;(...)V
     *
     * @param body 值文本
     * @return 是成员描述符返回 true
     */
    private static boolean isMemberDescriptor(String body) {
        return body.startsWith(METHOD_PREFIX) || body.startsWith(FIELD_PREFIX)
                || body.startsWith("<init>") || body.startsWith("<clinit>");
    }

    /**
     * 判断 refmap 值是不是一个类名
     *
     * 少数 mappings 条目直接映射类（例如 Mixin targets 里的内部类），
     * 形态是 net/minecraft/...，既没有描述符也没有冒号。
     *
     * @param body 值文本
     * @return 像类名返回 true
     */
    private static boolean looksLikeClassName(String body) {
        return (body.startsWith("net/minecraft/") || body.startsWith("com/mojang/"))
                && body.indexOf('/') > 0
                && body.indexOf(':') < 0
                && body.indexOf('(') < 0
                && body.indexOf(';') < 0;
    }

    /**
     * 改写不带 owner 的成员描述符
     *
     * 文档依据：11 号文档 3.5 节（refmap 与 accesswidener 的文本改写）
     *
     * 说明：
     *   · 构造器与静态初始化块没有 intermediary 名，只翻描述符
     *   · 其余成员按 名字 + 描述符 反查；查不到保留原样并计数
     *
     * @param body    成员描述符
     * @param stat    统计
     * @param samples 未解析样例
     * @return 改写后的描述符
     */
    private String rewriteRefmapDescriptor(String body, int[] stat, List<String> samples) {
        int paren = body.indexOf('(');
        if (paren < 0) {
            stat[1]++;
            addSample(samples, body, "成员描述符缺少参数表");
            return body;
        }

        String name = body.substring(0, paren);
        String desc = body.substring(paren);

        if ("<init>".equals(name) || "<clinit>".equals(name)) {
            stat[0]++;
            return name + mapDescriptor(desc);
        }

        boolean isField = name.startsWith(FIELD_PREFIX);
        String srg = memberBySignature(name, isField, desc);
        if (srg == null) {
            stat[1]++;
            addSample(samples, body, "签名不唯一或无映射");
            // 成员翻不动时至少把描述符里的类名翻掉
            return name + mapDescriptor(desc);
        }
        stat[0]++;
        return srg + mapDescriptor(desc);
    }

    /**
     * 改写 refmap mappings 段里的完整成员引用
     *
     * 形态：Lowner;member(desc)ret（值里没有冒号）。
     * mappings 段是 Mixin 运行期真正查询的部分，必须一起改写，
     * 否则 SRG 链上会把选择器查回 intermediary 名。
     *
     * @param body    完整成员引用
     * @param stat    统计
     * @param samples 未解析样例
     * @return 改写后的引用
     */
    private String rewriteRefmapMember(String body, int[] stat, List<String> samples) {
        int semicolon = body.indexOf(';');
        int paren = body.indexOf('(', semicolon + 1);
        if (semicolon <= 1 || paren <= semicolon + 1) {
            stat[1]++;
            addSample(samples, body, "成员引用格式不认识");
            return body;
        }
        String owner = body.substring(1, semicolon);
        String member = body.substring(semicolon + 1, paren);
        String desc = body.substring(paren);

        // 有些 refmap 已经是官方名 + SRG 成员：保持成员不变，只补描述符
        boolean officialOwner = isOfficialClass(owner);
        boolean specialMember = "<init>".equals(member) || "<clinit>".equals(member);
        // 不带 method_ / field_ 前缀的成员名在 refmap 里表示"未被混淆"，
        // 保持原名即可；main、set 这类 JDK / 接口实现都属于这种
        boolean finalMember = specialMember
                || (!member.startsWith(METHOD_PREFIX) && !member.startsWith(FIELD_PREFIX));

        String mappedOwner = officialOwner ? owner : mapOwner(owner);
        String srg;
        if (finalMember) {
            srg = member;
        } else {
            srg = officialOwner
                    ? chain.mapMethodOfOfficialOwner(owner, member, desc)
                    : chain.mapMethod(owner, member, desc);
            if (srg == null) {
                // 成员可能声明在父类/接口上：按签名兜底，与 accesswidener 的处理一致
                srg = memberBySignature(member, false, desc);
            }
        }
        if (mappedOwner == null || srg == null) {
            stat[1]++;
            addSample(samples, body, "签名不唯一或无映射");
            // 成员翻不动时至少把描述符里的类名翻掉，少留一点残留
            return "L" + (mappedOwner == null ? owner : mappedOwner)
                    + ';' + member + mapDescriptor(desc);
        }
        stat[0]++;
        return "L" + mappedOwner + ';' + srg + mapDescriptor(desc);
    }

    /**
     * 判断类名是否已经在官方命名空间
     *
     * intermediary 名同样以 net/minecraft/ 开头，只看前缀会把 class_XXXX
     * 误判成官方名；官方类名里不含 class_ 段。
     *
     * @param internalName 内部名
     * @return 已是官方名返回 true
     */
    private static boolean isOfficialClass(String internalName) {
        if (!internalName.startsWith("net/minecraft/")
                && !internalName.startsWith("com/mojang/")) {
            return false;
        }
        return !internalName.contains("class_");
    }

    /**
     * 类名映射，带内部类兜底
     *
     * tiny 表通常不给匿名类单独立项，只有外围类。这里先直接查，
     * 查不到就去掉最后一个 $ 后缀递归映射外围类，再把后缀接回去。
     *
     * @param internalName intermediary 内部名
     * @return 官方内部名；无法映射返回 null
     */
    private String mapOwner(String internalName) {
        String mapped = mapClass(internalName);
        if (mapped != null) {
            return mapped;
        }
        int dollar = internalName.lastIndexOf('$');
        if (dollar > 0) {
            String outer = mapClass(internalName.substring(0, dollar));
            if (outer != null) {
                return outer + internalName.substring(dollar);
            }
        }
        return null;
    }

    /**
     * 改写一条 refmap 值
     *
     * 两种形态：
     *   · 成员名:描述符
     *   · L所属类;成员名:描述符（带 owner，能精确定位）
     *
     * @param name    成员名或带 owner 的整段
     * @param desc    描述符
     * @param stat    统计
     * @param samples 未解析样例，可为空
     * @return 改写后的值
     */
    private String rewriteRefmapValue(String name, String desc, int[] stat,
                                      List<String> samples) {
        String owner = null;
        String member = name;

        if (member.startsWith("L")) {
            int semicolon = member.indexOf(';');
            if (semicolon > 0) {
                owner = member.substring(1, semicolon);
                member = member.substring(semicolon + 1);
            }
        }

        boolean specialMember = "<init>".equals(member) || "<clinit>".equals(member);
        // 没有 method_ / field_ 前缀表示该成员未被混淆，保持原名
        boolean finalMember = specialMember
                || (!member.startsWith(METHOD_PREFIX) && !member.startsWith(FIELD_PREFIX));
        boolean isField = member.startsWith(FIELD_PREFIX) || !desc.startsWith("(");
        String srg = null;
        String mappedOwner = null;

        if (owner != null) {
            mappedOwner = isOfficialClass(owner) ? owner : mapOwner(owner);
        }

        if (finalMember) {
            srg = member;
        } else if (owner != null) {
            // 带 owner 时直接按 owner 查，比签名兜底精确；
            // owner 已经是官方名时先反查回 intermediary 再走映射链
            boolean officialOwner = isOfficialClass(owner);
            if (isField) {
                srg = officialOwner
                        ? chain.mapFieldOfOfficialOwner(owner, member, desc)
                        : chain.mapField(owner, member, desc);
            } else {
                srg = officialOwner
                        ? chain.mapMethodOfOfficialOwner(owner, member, desc)
                        : chain.mapMethod(owner, member, desc);
            }
            if (srg == null) {
                // 声明可能在父类/接口上
                srg = memberBySignature(member, isField, desc);
            }
        } else {
            srg = memberBySignature(member, isField, desc);
        }

        if (srg == null || (owner != null && mappedOwner == null)) {
            stat[1]++;
            addSample(samples, name + ':' + desc, "签名不唯一或无映射");
            return name + ':' + desc;
        }

        stat[0]++;
        String prefix = (owner != null && mappedOwner != null)
                ? 'L' + mappedOwner + ';' : "";
        return prefix + srg + ':' + mapDescriptor(desc);
    }

    /**
     * 找 JSON 字符串的结束引号
     *
     * @param text  JSON 文本
     * @param start 内容起始下标
     * @return 结束引号下标；没有返回 -1
     */
    private static int findStringEnd(String text, int start) {
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '"') {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // accesswidener 重映射
    // ------------------------------------------------------------------

    /**
     * 改写 accesswidener 文本
     *
     * 结构：第一行是 accessWidener v1 &lt;命名空间&gt;，之后每行
     * accessible|extendable|mutable + class|method|field + 目标。
     * 命名空间改成 named 并加注释说明实际是 SRG，避免被当成官方映射解读。
     *
     * @param text             原始文本
     * @param stat             输出统计：[0] 直接命中，[1] 未解析，[2] 父链回退，[3] 签名兜底
     * @param samples          未解析行的样例收集器，可为空
     * @param inheritedSamples 回退命中样例，可为空
     * @return 改写后的文本
     */
    public String rewriteAccessWidener(String text, int[] stat, List<String> samples,
                                       List<String> inheritedSamples) {
        if (text == null || text.isEmpty()) {
            return text;
        }

        String[] lines = text.split("\n", -1);

        // 先看首行的命名空间：只有 intermediary 才能用这张链转换。
        // named / official 的文件保持原样并整体计为未解析，交给后续流程决定
        String namespace = namespaceOf(lines.length > 0 ? lines[0] : "");
        if (!"intermediary".equals(namespace)) {
            for (int i = 1; i < lines.length; i++) {
                String trimmed = lines[i].trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    stat[1]++;
                }
            }
            if (samples != null && lines.length > 1) {
                samples.add("命名空间为 " + (namespace.isEmpty() ? "未知" : namespace)
                        + "，整份未转换");
            }
            return text;
        }

        StringBuilder out = new StringBuilder(text.length() + 256);
        for (int i = 0; i < lines.length; i++) {
            String rewritten = rewriteAccessWidenerLine(
                    lines[i], i == 0, stat, samples, inheritedSamples);
            out.append(rewritten);
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    /**
     * 取 accesswidener 首行的命名空间
     *
     * @param header 首行
     * @return 命名空间；格式不认识返回空串
     */
    private static String namespaceOf(String header) {
        String[] parts = header.trim().split("\\s+");
        return parts.length >= 3 ? parts[2] : "";
    }

    /**
     * 改写一行 accesswidener
     *
     * @param line     原始行
     * @param isHeader 是否首行
     * @param stat     统计
     * @param samples  未解析行样例，可为空
     * @param inheritedSamples 父链回退命中样例，可为空
     * @return 改写后的行
     */
    private String rewriteAccessWidenerLine(String line, boolean isHeader, int[] stat,
                                            List<String> samples,
                                            List<String> inheritedSamples) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return line;
        }

        if (isHeader) {
            // 命名空间字段必须保留三个 token 的形式，否则读取器解析不了
            String[] parts = trimmed.split("\\s+");
            if (parts.length >= 3) {
                return "accessWidener\t" + parts[1] + "\tnamed";
            }
            return line;
        }

        if (trimmed.startsWith("transitive-")) {
            // 前缀与访问级别连在一起（transitive-accessible），拆开后只保留访问级别。
            // 传递性对"我们自己给 MC 类放宽访问"没有意义，转换后按普通条目处理
            int space = firstWhitespace(trimmed);
            if (space < 0) {
                stat[1]++;
                addSample(samples, trimmed, "缺少目标");
                return line;
            }
            String keyword = trimmed.substring(0, space);
            String rest = trimmed.substring(space + 1).trim();
            String access = keyword.substring("transitive-".length());
            if (access.isEmpty() || rest.isEmpty() || rest.startsWith("transitive-")) {
                stat[1]++;
                addSample(samples, trimmed, "前缀嵌套");
                return line;
            }
            // 拼回普通条目的形状（访问级别 + 类型 + 目标）再交给同一套逻辑处理
            return rewriteAccessWidenerLine(access + '\t' + rest, false, stat, samples,
                    inheritedSamples);
        }

        String[] parts = trimmed.split("\\s+");
        if (parts.length < 3) {
            stat[1]++;
            addSample(samples, trimmed, "字段不足");
            return line;
        }

        String access = parts[0];
        String target = parts[1];

        if ("class".equals(target)) {
            String mapped = mapClass(parts[2]);
            if (mapped == null) {
                stat[1]++;
                addSample(samples, parts[2], chain.obfClassOf(parts[2]) == null
                        ? "类不在 intermediary 表" : "有 intermediary 名，缺官方名");
                return line;
            }
            stat[0]++;
            return access + "\tclass\t" + mapped;
        }

        if ("method".equals(target) || "field".equals(target)) {
            if (parts.length < 5) {
                stat[1]++;
                addSample(samples, trimmed, "字段不足");
                return line;
            }
            String owner = parts[2];
            String name = parts[3];
            String desc = parts[4];

            String mappedOwner = mapClass(owner);
            if (mappedOwner == null) {
                stat[1]++;
                addSample(samples, owner, chain.obfClassOf(owner) == null
                        ? "类不在 intermediary 表" : "有 intermediary 名，缺官方名");
                return line;
            }

            // 构造器与静态初始化块不参与成员改名，但描述符照样要翻
            String mappedName = name;
            String declaredOwner = mappedOwner;
            if (!name.equals("<init>") && !name.equals("<clinit>")) {
                boolean isField = "field".equals(target);
                String srg = isField ? chain.mapField(owner, name, desc)
                        : chain.mapMethod(owner, name, desc);

                if (srg == null) {
                    // 目标可能声明在父类或接口上（§3.3）：按 JVMS 顺序回溯声明类
                    Resolved fallback = resolveInherited(mappedOwner, name, isField, desc);
                    if (fallback == null) {
                        stat[1]++;
                        addSample(samples, owner + '.' + name + ':' + desc, "成员无映射");
                        return line;
                    }
                    srg = fallback.srg;
                    declaredOwner = fallback.owner;
                    // 声明类仍是本类，说明缺的是映射行而不是继承关系，单独计数
                    boolean selfDeclared = declaredOwner.equals(mappedOwner);
                    stat[selfDeclared ? 3 : 2]++;
                    addInheritedSample(inheritedSamples,
                            (selfDeclared ? "签名兜底: " : "父链: ")
                                    + owner + '.' + name + ':' + desc + " → "
                                    + declaredOwner + '.' + srg + ':'
                                    + mapDescriptor(desc));
                } else {
                    stat[0]++;
                }
                mappedName = srg;
            } else {
                stat[0]++;
            }

            return access + '\t' + target + '\t' + declaredOwner
                    + '\t' + mappedName + '\t' + mapDescriptor(desc);
        }

        stat[1]++;
        addSample(samples, trimmed, "类型不认识");
        return line;
    }

    /**
     * 父链回退：按签名取 SRG 名，再用类层级确认声明类
     *
     * 依据：11 号文档 3.3 节（目标名统一）与 JVMS 5.4.3.2 / 5.4.3.3。
     * accesswidener 允许指向继承成员，只按"声明类 + 成员"精确查表会漏掉它们。
     *
     * 两步都必须成立才算命中：
     *   · 签名反查得到唯一 SRG 名（同一签名多解时链上给空串，这里按未解析处理）
     *   · 该 SRG 名 + 官方描述符确实在起始类或其祖先上声明
     * 只满足第一步不写出去，避免把同名成员挪到错误的类上。
     *
     * 命中分两种：声明类是起始类本身（映射缺行，签名兜底），
     * 或声明类是祖先（目标确实继承而来，父链回退）。
     *
     * @param mappedOwner 官方类名
     * @param name        intermediary 成员名
     * @param isField     true 查字段
     * @param desc        intermediary 描述符
     * @return 声明类 + SRG 名；不可确认返回 null
     */
    private Resolved resolveInherited(String mappedOwner, String name,
                                      boolean isField, String desc) {
        if (hierarchy == null) {
            return null;
        }
        String srg = memberBySignature(name, isField, desc);
        if (srg == null) {
            return null;
        }
        String officialDesc = mapDescriptor(desc);
        String declared = isField
                ? ClassHierarchy.resolveField(hierarchy, mappedOwner, srg, officialDesc)
                : ClassHierarchy.resolveMethod(hierarchy, mappedOwner, srg, officialDesc);
        return declared == null ? null : new Resolved(declared, srg);
    }

    /**
     * 回退解析的结果
     */
    private static final class Resolved {
        /** 声明该成员的官方类名 */
        final String owner;
        /** SRG 成员名 */
        final String srg;

        Resolved(String owner, String srg) {
            this.owner = owner;
            this.srg = srg;
        }
    }

    /**
     * 记录一条父链回退样例，最多 5 条
     *
     * @param samples 收集器，可为空
     * @param text    描述
     */
    private static void addInheritedSample(List<String> samples, String text) {
        if (samples != null && samples.size() < 5) {
            samples.add(text);
        }
    }

    /**
     * 取第一个空白字符的位置
     *
     * accesswidener 用制表符也用空格作分隔，两者都要认
     *
     * @param text 文本
     * @return 下标；没有空白返回 -1
     */
    private static int firstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 记录一条未解析样例
     *
     * @param samples 收集器，可为空
     * @param detail  细节
     * @param reason  原因
     */
    private static void addSample(List<String> samples, String detail, String reason) {
        if (samples != null && samples.size() < 20) {
            samples.add(reason + ": " + detail);
        }
    }
}
