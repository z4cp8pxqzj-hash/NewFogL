package com.newfogl.loader.version;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ModVersion - 模组版本号
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 把版本字符串解析成可比较的结构
 *   · 按加载器的语义比较版本
 *   · 供 VersionPredicate 判断版本是否落在区间内
 *
 * 不负责：
 *   · 解析区间写法（由 VersionPredicate 负责）
 *   · 读取模组元数据（由 FabricParser / ForgeParser 负责）
 *
 * 判定规则：
 *   · Fabric 语义：第一个减号之后是预发布段，低于同基线正式版
 *       1.20.1-2.6.22 < 1.20.1
 *       1.20.1-2.6.22 > 1.20.1-2.4.32
 *   · Forge / NeoForge 语义：减号是分隔符
 *       1.20.1-47.2.0 > 1.20.1
 *       1.0.0-beta < 1.0.0
 *   · 加号之后在 Fabric 语义里是构建元数据，不参与比较
 *   · 基线按点、下划线、减号和数字字母边界切段
 *   · 数字段按数值比较，字母段按字典比较，数字段低于字母段
 *   · 缺段按 0 补齐，预发布段全等时短者更低
 *
 * 被依赖：
 *   · VersionPredicate - 区间判断
 *   · DependencyChecker - 依赖版本校验
 */
public final class ModVersion implements Comparable<ModVersion> {

    /** Maven 风格的已知限定词，数值越小越早 */
    private static final Map<String, Integer> QUALIFIERS = new HashMap<>();

    static {
        QUALIFIERS.put("alpha", 0);
        QUALIFIERS.put("a", 0);
        QUALIFIERS.put("beta", 1);
        QUALIFIERS.put("b", 1);
        QUALIFIERS.put("milestone", 2);
        QUALIFIERS.put("m", 2);
        QUALIFIERS.put("rc", 3);
        QUALIFIERS.put("cr", 3);
        QUALIFIERS.put("snapshot", 4);
        QUALIFIERS.put("pre", 4);
        QUALIFIERS.put("preview", 4);
    }

    /** 原始文本，用于日志和报错 */
    private final String raw;

    /** 基线段 */
    private final List<String> base;

    /** 附加段：Fabric 语义下是预发布段，Maven 语义下是减号后的追加段 */
    private final List<String> extra;

    /** 是否带附加段 */
    private final boolean hasExtra;

    /** 比较语义 */
    private final VersionStyle style;

    private ModVersion(String raw, List<String> base, List<String> extra,
                       boolean hasExtra, VersionStyle style) {
        this.raw = raw;
        this.base = base;
        this.extra = extra;
        this.hasExtra = hasExtra;
        this.style = style;
    }

    /**
     * 按 Fabric 语义解析版本字符串
     *
     * @param text 版本字符串，允许为空
     * @return 版本对象；空串按 0 处理
     */
    public static ModVersion parse(String text) {
        return parse(text, VersionStyle.FABRIC);
    }

    /**
     * 按指定语义解析版本字符串
     *
     * @param text  版本字符串，允许为空
     * @param style 比较语义
     * @return 版本对象；空串按 0 处理
     */
    public static ModVersion parse(String text, VersionStyle style) {
        String raw = text == null ? "" : text.trim();
        String value = stripLeadingV(raw);
        VersionStyle actual = style == null ? VersionStyle.FABRIC : style;

        int cut = firstSeparator(value);
        String baseText = cut >= 0 ? value.substring(0, cut) : value;
        String extraText = cut >= 0 ? value.substring(cut + 1) : "";

        if (actual == VersionStyle.FABRIC) {
            // Fabric：加号是构建元数据，先截掉；第一个减号之后是预发布段
            int plus = value.indexOf('+');
            if (plus >= 0) {
                value = value.substring(0, plus);
            }
            int dash = value.indexOf('-');
            baseText = dash >= 0 ? value.substring(0, dash) : value;
            extraText = dash >= 0 ? value.substring(dash + 1) : "";
        }

        return new ModVersion(raw, tokenize(baseText), tokenize(extraText),
                !extraText.isEmpty(), actual);
    }

    /**
     * 找第一个分隔符
     *
     * @param value 版本文本
     * @return 减号或加号的位置；没有返回 -1
     */
    private static int firstSeparator(String value) {
        int dash = value.indexOf('-');
        int plus = value.indexOf('+');
        if (dash < 0) {
            return plus;
        }
        if (plus < 0) {
            return dash;
        }
        return Math.min(dash, plus);
    }

    /**
     * 原始版本文本
     *
     * @return 例如 "1.20.1-2.6.22"
     */
    public String getRaw() {
        return raw;
    }

    /**
     * 比较语义
     *
     * @return FABRIC 或 MAVEN
     */
    public VersionStyle getStyle() {
        return style;
    }

    /**
     * 去掉常见的 v 前缀
     *
     * @param value 版本文本
     * @return 去掉前缀后的文本
     */
    private static String stripLeadingV(String value) {
        if (value.length() > 1
                && (value.charAt(0) == 'v' || value.charAt(0) == 'V')
                && Character.isDigit(value.charAt(1))) {
            return value.substring(1);
        }
        return value;
    }

    /**
     * 切分版本段
     *
     * @param text 基线或附加文本
     * @return 段列表；空文本返回空列表
     */
    private static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return tokens;
        }

        StringBuilder current = new StringBuilder();
        Boolean digit = null;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (c == '.' || c == '_' || c == '-' || c == '+') {
                flush(tokens, current);
                digit = null;
                continue;
            }

            boolean nowDigit = Character.isDigit(c);
            if (digit != null && digit != nowDigit) {
                flush(tokens, current);
            }
            current.append(c);
            digit = nowDigit;
        }

        flush(tokens, current);
        return tokens;
    }

    /**
     * 把缓冲区内容加入段列表
     *
     * @param tokens  段列表
     * @param current 缓冲区
     */
    private static void flush(List<String> tokens, StringBuilder current) {
        if (current.length() > 0) {
            tokens.add(current.toString());
            current.setLength(0);
        }
    }

    @Override
    public int compareTo(ModVersion other) {
        if (other == null) {
            return 1;
        }
        if (style != other.style) {
            // 混用两种语义时，按当前对象的语义重新解析对方
            other = parse(other.raw, style);
        }

        int baseCompare = compareTokens(base, other.base);
        if (baseCompare != 0) {
            return baseCompare;
        }

        if (style == VersionStyle.MAVEN) {
            return compareMavenExtra(extra, other.extra);
        }

        if (!hasExtra && other.hasExtra) {
            return 1;
        }
        if (hasExtra && !other.hasExtra) {
            return -1;
        }
        if (!hasExtra) {
            return 0;
        }

        int extraCompare = compareTokens(extra, other.extra);
        if (extraCompare != 0) {
            return extraCompare;
        }

        return Integer.compare(extra.size(), other.extra.size());
    }

    /**
     * 逐段比较
     *
     * @param a 左段列表
     * @param b 右段列表
     * @return 负数、零或正数
     */
    private static int compareTokens(List<String> a, List<String> b) {
        int length = Math.max(a.size(), b.size());
        for (int i = 0; i < length; i++) {
            String left = i < a.size() ? a.get(i) : "0";
            String right = i < b.size() ? b.get(i) : "0";

            int compare = compareToken(left, right);
            if (compare != 0) {
                return compare;
            }
        }
        return 0;
    }

    /**
     * 比较单个段
     *
     * @param left  左段
     * @param right 右段
     * @return 负数、零或正数
     */
    private static int compareToken(String left, String right) {
        boolean leftNumeric = isNumeric(left);
        boolean rightNumeric = isNumeric(right);

        if (leftNumeric && rightNumeric) {
            return new BigInteger(left).compareTo(new BigInteger(right));
        }
        if (leftNumeric) {
            return -1;
        }
        if (rightNumeric) {
            return 1;
        }

        int ignoreCase = left.compareToIgnoreCase(right);
        return ignoreCase != 0 ? ignoreCase : left.compareTo(right);
    }

    /**
     * 比较 Maven 语义的附加段
     *
     * 规则：
     *   · 限定词（alpha/beta/rc/snapshot）低于正式版
     *   · 缺段视作正式版
     *   · 未知字符串高于正式版
     *   · 数字段高于正式版
     *
     * @param a 左附加段
     * @param b 右附加段
     * @return 负数、零或正数
     */
    private static int compareMavenExtra(List<String> a, List<String> b) {
        int length = Math.max(a.size(), b.size());
        for (int i = 0; i < length; i++) {
            String left = i < a.size() ? a.get(i) : null;
            String right = i < b.size() ? b.get(i) : null;

            int compare = compareMavenToken(left, right);
            if (compare != 0) {
                return compare;
            }
        }
        return 0;
    }

    /**
     * 比较 Maven 语义的单个附加段
     *
     * @param left  左段，null 表示缺段
     * @param right 右段，null 表示缺段
     * @return 负数、零或正数
     */
    private static int compareMavenToken(String left, String right) {
        int leftRank = mavenCategory(left);
        int rightRank = mavenCategory(right);

        if (leftRank != rightRank) {
            return Integer.compare(leftRank, rightRank);
        }

        switch (leftRank) {
            case 0:
                int leftOrder = qualifierOrder(left);
                int rightOrder = qualifierOrder(right);
                if (leftOrder != rightOrder) {
                    return Integer.compare(leftOrder, rightOrder);
                }
                return left.compareToIgnoreCase(right);
            case 2:
                return left.compareToIgnoreCase(right);
            case 3:
                return new BigInteger(left).compareTo(new BigInteger(right));
            default:
                return 0;
        }
    }

    /**
     * Maven 附加段的类别
     *
     * @param token 段，null 表示缺段
     * @return 0 限定词、1 正式版、2 未知字符串、3 数字
     */
    private static int mavenCategory(String token) {
        if (token == null) {
            return 1;
        }
        if (isNumeric(token)) {
            return 3;
        }
        if (QUALIFIERS.containsKey(token.toLowerCase(Locale.ROOT))) {
            return 0;
        }
        return 2;
    }

    /**
     * 已知限定词的顺序
     *
     * @param token 限定词
     * @return 顺序值；未知返回 0
     */
    private static int qualifierOrder(String token) {
        Integer order = QUALIFIERS.get(token.toLowerCase(Locale.ROOT));
        return order == null ? 0 : order;
    }

    /**
     * 判断是否为纯数字段
     *
     * @param token 段
     * @return 纯数字返回 true
     */
    private static boolean isNumeric(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        return raw;
    }
}
