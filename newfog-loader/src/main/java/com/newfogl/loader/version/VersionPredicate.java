package com.newfogl.loader.version;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * VersionPredicate - 版本区间判定
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 判断某个版本是否满足依赖声明里的区间写法
 *   · 支持 Fabric / Forge 常见的全部写法，避免同一套规则在三个加载器里各写一遍
 *   · 按 VersionStyle 选择 Fabric 或 Maven 的版本比较语义
 *
 * 不负责：
 *   · 版本解析与比较（由 ModVersion 负责）
 *   · 读取元数据（由 FabricParser / ForgeParser 负责）
 *
 * 支持的写法：
 *   · "*"、"x"              任意版本
 *   · "1.2.3"               精确匹配（缺段按 0 补齐）
 *   · ">=1.2"、">1.2"、"<=1.2"、"<1.2"、"="1.2"、"=="1.2"
 *   · "1.2.x"、"1.2.*"、"1.x"   通配区间
 *   · "~1.2.3"              允许最后一位变化，上界 1.3.0
 *   · "^1.2.3"              不允许首个非零位变化，上界 2.0.0
 *   · "[1.0,2.0)"、"(1.0,2.0]"、"[1.0,)"   Maven 区间
 *   · ">=1.0 <2.0"          空格表示同时满足
 *   · ">=1.0 || >=2.0"      双竖线表示任一满足
 *
 * 被依赖：
 *   · DependencyChecker - 依赖版本校验
 */
public final class VersionPredicate {

    /** 比较语义 */
    private final VersionStyle style;

    private VersionPredicate(VersionStyle style) {
        this.style = style;
    }

    /**
     * 按 Fabric 语义判断版本是否满足区间
     *
     * @param version   本地版本，可为空
     * @param predicate 区间写法，可为空
     * @return 满足返回 true
     */
    public static boolean matches(String version, String predicate) {
        return matches(version, predicate, VersionStyle.FABRIC);
    }

    /**
     * 按指定语义判断版本是否满足区间
     *
     * @param version   本地版本，可为空
     * @param predicate 区间写法，可为空
     * @param style     比较语义
     * @return 满足返回 true
     */
    public static boolean matches(String version, String predicate, VersionStyle style) {
        VersionStyle actual = style == null ? VersionStyle.FABRIC : style;
        return new VersionPredicate(actual).test(version, predicate);
    }

    /**
     * 执行判定
     *
     * @param version   本地版本
     * @param predicate 区间写法
     * @return 满足返回 true
     */
    private boolean test(String version, String predicate) {
        String text = decodeUnicode(predicate == null ? "" : predicate.trim());
        if (text.isEmpty()) {
            return true;
        }

        ModVersion parsed = (version == null || version.trim().isEmpty())
                ? null
                : parseVersion(version);

        for (String branch : text.split("\\|\\|")) {
            String part = branch.trim();
            if (part.isEmpty() || "*".equals(part)) {
                return true;
            }
            if (parsed == null) {
                continue;
            }
            if (matchesBranch(parsed, part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断单条分支
     *
     * @param version 本地版本
     * @param branch  不含双竖线的区间
     * @return 满足返回 true
     */
    private boolean matchesBranch(ModVersion version, String branch) {
        List<String> terms = splitTerms(branch);
        if (terms.isEmpty()) {
            return true;
        }
        for (String term : terms) {
            if (!matchesTerm(version, term)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 切分空格连接的多个条件
     *
     * @param branch 单条分支
     * @return 条件列表
     *
     * 注意事项：
     *   · Maven 区间内部可能有空格，例如 "[1.0, 2.0)"
     *   · 单独的运算符要与后面的版本合并，例如 ">= 1.2.3"
     */
    private static List<String> splitTerms(String branch) {
        List<String> raw = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inRange = false;

        for (int i = 0; i < branch.length(); i++) {
            char c = branch.charAt(i);

            if (inRange) {
                current.append(c);
                if (c == ']' || c == ')') {
                    inRange = false;
                    raw.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }

            if ((c == '[' || c == '(') && current.length() == 0) {
                inRange = true;
                current.append(c);
                continue;
            }

            if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    raw.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }

            current.append(c);
        }

        if (current.length() > 0) {
            raw.add(current.toString());
        }

        List<String> terms = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String token = raw.get(i);
            if (isBareOperator(token) && i + 1 < raw.size()) {
                terms.add(token + raw.get(++i));
            } else {
                terms.add(token);
            }
        }
        return terms;
    }

    /**
     * 判断是否是单独的运算符
     *
     * @param token 词
     * @return 是返回 true
     */
    private static boolean isBareOperator(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        return ">=".equals(lower) || "<=".equals(lower) || ">".equals(lower)
                || "<".equals(lower) || "=".equals(lower) || "==".equals(lower)
                || "~".equals(lower) || "^".equals(lower);
    }

    /**
     * 判断单个条件
     *
     * @param version 本地版本
     * @param term    条件
     * @return 满足返回 true
     */
    private boolean matchesTerm(ModVersion version, String term) {
        String value = stripLeadingV(term.trim());
        if (value.isEmpty() || "*".equals(value) || "x".equalsIgnoreCase(value)) {
            return true;
        }

        if (value.startsWith("[") || value.startsWith("(")) {
            return matchesMavenRange(version, value);
        }
        if (value.startsWith(">=")) {
            return compareAtLeast(version, value.substring(2), true);
        }
        if (value.startsWith("<=")) {
            return compareAtMost(version, value.substring(2), true);
        }
        if (value.startsWith("==")) {
            return version.compareTo(parseVersion(value.substring(2))) == 0;
        }
        if (value.startsWith("=")) {
            return version.compareTo(parseVersion(value.substring(1))) == 0;
        }
        if (value.startsWith(">")) {
            return compareAtLeast(version, value.substring(1), false);
        }
        if (value.startsWith("<")) {
            return compareAtMost(version, value.substring(1), false);
        }
        if (value.startsWith("~")) {
            return matchesTilde(version, value.substring(1));
        }
        if (value.startsWith("^")) {
            return matchesCaret(version, value.substring(1));
        }
        if (hasWildcard(value)) {
            return matchesWildcard(version, value);
        }

        // 裸版本：语义按比较风格区分
        //   · FABRIC：精确匹配（缺段按 0 补齐），1.2.3 只匹配 1.2.3
        //   · MAVEN（Forge/NeoForge）：versionRange 裸版本表示"最低版本要求"，
        //     即 [2.11.5,)，2.12.42 应满足 2.11.5
        if (style == VersionStyle.MAVEN) {
            return version.compareTo(parseVersion(value)) >= 0;
        }
        return version.compareTo(parseVersion(value)) == 0;
    }

    /**
     * 比较下界
     *
     * @param version   本地版本
     * @param text      下界文本
     * @param inclusive 是否含等号
     * @return 满足返回 true
     */
    private boolean compareAtLeast(ModVersion version, String text, boolean inclusive) {
        int compare = version.compareTo(parseVersion(text));
        return inclusive ? compare >= 0 : compare > 0;
    }

    /**
     * 比较上界
     *
     * @param version   本地版本
     * @param text      上界文本
     * @param inclusive 是否含等号
     * @return 满足返回 true
     */
    private boolean compareAtMost(ModVersion version, String text, boolean inclusive) {
        int compare = version.compareTo(parseVersion(text));
        return inclusive ? compare <= 0 : compare < 0;
    }

    /**
     * 判断 Maven 区间
     *
     * @param version 本地版本
     * @param range   区间文本
     * @return 满足返回 true
     */
    private boolean matchesMavenRange(ModVersion version, String range) {
        char open = range.charAt(0);
        char close = range.charAt(range.length() - 1);
        if ((open != '[' && open != '(') || (close != ']' && close != ')')) {
            return version.compareTo(parseVersion(range)) == 0;
        }

        String inner = range.substring(1, range.length() - 1).trim();
        int comma = inner.indexOf(',');
        if (comma < 0) {
            return open == '[' && close == ']'
                    && version.compareTo(parseVersion(inner)) == 0;
        }

        String low = inner.substring(0, comma).trim();
        String high = inner.substring(comma + 1).trim();

        // 通配边界 * 或 x 表示任意版本，视作无边（[*,) 即 >=0，*) 即无约束）
        if (!low.isEmpty() && !isWildcardBound(low)) {
            int compare = version.compareTo(parseVersion(low));
            if (open == '[' ? compare < 0 : compare <= 0) {
                return false;
            }
        }
        if (!high.isEmpty() && !isWildcardBound(high)) {
            int compare = version.compareTo(parseVersion(high));
            if (close == ']' ? compare > 0 : compare >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断 Maven 区间边界是否是通配任意版本
     *
     * @param bound 边界文本
     * @return 是通配返回 true
     */
    private static boolean isWildcardBound(String bound) {
        if (bound.isEmpty()) {
            return false;
        }
        for (int i = 0; i < bound.length(); i++) {
            char c = bound.charAt(i);
            if (c != '*' && c != 'x' && c != 'X') {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断通配区间
     *
     * @param version 本地版本
     * @param text    带 x 或星号的区间
     * @return 满足返回 true
     */
    private boolean matchesWildcard(ModVersion version, String text) {
        String base = stripPrerelease(text);
        String[] parts = base.split("\\.");

        List<String> prefix = new ArrayList<>();
        boolean wildcard = false;
        for (String part : parts) {
            if ("x".equalsIgnoreCase(part) || "*".equals(part)) {
                wildcard = true;
                break;
            }
            prefix.add(part);
        }

        if (!wildcard || prefix.isEmpty()) {
            return true;
        }

        String lower = String.join(".", prefix);
        if (version.compareTo(parseVersion(lower)) < 0) {
            return false;
        }

        String upper = incrementLast(prefix);
        return upper == null || version.compareTo(parseVersion(upper)) < 0;
    }

    /**
     * 判断波浪号区间
     *
     * @param version 本地版本
     * @param text    波浪号后面的版本
     * @return 满足返回 true
     */
    private boolean matchesTilde(ModVersion version, String text) {
        List<Integer> numbers = numericParts(stripPrerelease(text));
        if (numbers.isEmpty()) {
            return version.compareTo(parseVersion(text)) >= 0;
        }

        if (version.compareTo(parseVersion(text)) < 0) {
            return false;
        }

        int index = numbers.size() >= 2 ? 1 : 0;
        List<Integer> upper = new ArrayList<>(numbers.subList(0, index + 1));
        upper.set(index, upper.get(index) + 1);

        return version.compareTo(parseVersion(joinNumbers(upper))) < 0;
    }

    /**
     * 判断插入号区间
     *
     * @param version 本地版本
     * @param text    插入号后面的版本
     * @return 满足返回 true
     */
    private boolean matchesCaret(ModVersion version, String text) {
        List<Integer> numbers = numericParts(stripPrerelease(text));
        if (numbers.isEmpty()) {
            return version.compareTo(parseVersion(text)) >= 0;
        }

        if (version.compareTo(parseVersion(text)) < 0) {
            return false;
        }

        int index = -1;
        for (int i = 0; i < numbers.size(); i++) {
            if (numbers.get(i) != 0) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            index = numbers.size() - 1;
        }

        List<Integer> upper = new ArrayList<>(numbers.subList(0, index + 1));
        upper.set(index, upper.get(index) + 1);

        return version.compareTo(parseVersion(joinNumbers(upper))) < 0;
    }

    /**
     * 按当前语义解析版本
     *
     * @param text 版本文本
     * @return 版本对象
     */
    private ModVersion parseVersion(String text) {
        return ModVersion.parse(text, style);
    }

    /**
     * 在最后一段上加一
     *
     * @param parts 版本段
     * @return 新版本文本；没有数字段时返回 null
     */
    private static String incrementLast(List<String> parts) {
        List<String> copy = new ArrayList<>(parts);

        int last = copy.size() - 1;
        while (last >= 0 && !isNumeric(copy.get(last))) {
            last--;
        }
        if (last < 0) {
            return null;
        }

        long number;
        try {
            number = Long.parseLong(copy.get(last));
        } catch (NumberFormatException e) {
            return null;
        }

        copy.set(last, String.valueOf(number + 1));
        return String.join(".", copy.subList(0, last + 1));
    }

    /**
     * 去掉预发布段
     *
     * @param text 版本文本
     * @return 基线文本
     */
    private static String stripPrerelease(String text) {
        String value = text;
        int plus = value.indexOf('+');
        if (plus >= 0) {
            value = value.substring(0, plus);
        }
        int dash = value.indexOf('-');
        if (dash >= 0) {
            value = value.substring(0, dash);
        }
        return value;
    }

    /**
     * 取数字段
     *
     * @param text 基线文本
     * @return 数字列表；遇到非数字段即停止
     */
    private static List<Integer> numericParts(String text) {
        List<Integer> numbers = new ArrayList<>();
        for (String part : text.split("\\.")) {
            if (!isNumeric(part)) {
                break;
            }
            try {
                numbers.add(Integer.parseInt(part));
            } catch (NumberFormatException e) {
                break;
            }
        }
        return numbers;
    }

    /**
     * 拼接数字段
     *
     * @param numbers 数字列表
     * @return 点分文本
     */
    private static String joinNumbers(List<Integer> numbers) {
        StringBuilder sb = new StringBuilder();
        for (Integer number : numbers) {
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(number);
        }
        return sb.toString();
    }

    /**
     * 判断是否包含通配段
     *
     * @param text 区间文本
     * @return 包含返回 true
     */
    private static boolean hasWildcard(String text) {
        for (String part : text.split("\\.")) {
            if ("x".equalsIgnoreCase(part) || "*".equals(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断是否纯数字
     *
     * @param text 文本
     * @return 纯数字返回 true
     */
    private static boolean isNumeric(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 去掉 v 前缀
     *
     * @param text 文本
     * @return 去掉前缀后的文本
     */
    private static String stripLeadingV(String text) {
        if (text.length() > 1
                && (text.charAt(0) == 'v' || text.charAt(0) == 'V')
                && Character.isDigit(text.charAt(1))) {
            return text.substring(1);
        }
        return text;
    }

    /**
     * 还原 JSON 里的四位十六进制转义
     *
     * @param input 原始文本
     * @return 还原后的文本
     */
    private static String decodeUnicode(String input) {
        if (input == null || input.indexOf('\\') < 0) {
            return input == null ? "" : input;
        }

        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '\\' && i + 5 < input.length() && input.charAt(i + 1) == 'u') {
                try {
                    int code = Integer.parseInt(input.substring(i + 2, i + 6), 16);
                    sb.append((char) code);
                    i += 6;
                    continue;
                } catch (NumberFormatException e) {
                    // 不是合法转义，按原样保留
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }
}
