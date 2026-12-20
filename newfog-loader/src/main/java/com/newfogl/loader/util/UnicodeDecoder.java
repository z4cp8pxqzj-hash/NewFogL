package com.newfogl.loader.util;

/**
 * UnicodeDecoder - 反斜杠 u 加 4 位十六进制的字面反转义
 *
 * 用途：mods.toml / fabric.mod.json 的版本区间字符串里可能带
 * 反斜杠 u 形式的 Unicode 转义，展示与比较前统一还原。
 * 注释里不写反斜杠 u 加 XXXX 的样例：javac 在词法分析前就处理 Unicode 转义，
 * 注释中的非法转义同样会让整个文件编译失败。
 *
 * M03-010 修复：此逻辑原先在 DependencyChecker、MultiVersionReport、
 * VersionPredicate 三处各持一份拷贝，修改转义规则时容易漏改——
 * 下沉到 util 单份实现，三处调用复用。
 *
 * 行为口径（与原三份拷贝的核心逻辑一致）：
 *   · null 入参返回 null（调用方需要空串的自行适配）
 *   · 非法转义（不足 4 位十六进制 / 越界）按原字符保留，不抛异常
 *   · 不含反斜杠时原样返回
 *
 * @author NewFogL
 * @since 1.3.0
 */
public final class UnicodeDecoder {

    private UnicodeDecoder() {
    }

    /**
     * 还原反斜杠 u 形式的 Unicode 转义
     *
     * @param input 可能含转义的文本
     * @return 还原后的文本；入参为 null 返回 null
     */
    public static String decode(String input) {
        if (input == null || input.indexOf('\\') < 0) {
            return input;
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
