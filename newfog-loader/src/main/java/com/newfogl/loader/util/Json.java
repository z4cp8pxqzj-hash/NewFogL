package com.newfogl.loader.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Json - 极简 JSON 读取工具
 *
 * 文档依据：03 号文档 12.3 节（版本 json 合并）
 *
 * 职责：
 *   · 把 version json 解析为 Map / List / String / Double / Boolean / null
 *   · 提供按字段取值的便捷方法，避免调用方到处强转
 *
 * 不负责：
 *   · 写 JSON（合并结果由版本 json 原样拼装，不需要回写）
 *   · 数字精度区分（统一按 double 存储，整数字段由调用方转 int）
 *
 * 依赖：
 *   · 无第三方库
 *
 * 被依赖：
 *   · VersionJsonMerger、LaunchCommandBuilder
 */
public final class Json {

    /** 原始文本 */
    private final String text;
    /** 当前读取位置 */
    private int pos;

    private Json(String text) {
        this.text = text;
        this.pos = 0;
    }

    /**
     * 解析一段 JSON 文本
     *
     * @param text JSON 文本
     * @return Map / List / String / Double / Boolean / null
     */
    public static Object parse(String text) {
        // M01-007 修复：null / 全空白输入不再 NPE，按空文档返回 null；
        // asObject(null) 会收敛为空 Map，调用方回退默认值即可
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        Json reader = new Json(text);
        reader.skipSpace();
        Object value = reader.readValue();
        reader.skipSpace();
        return value;
    }

    /**
     * 读取并解析一个 JSON 文件
     *
     * @param file 文件路径
     * @return 顶层对象；顶层不是对象时返回空 Map
     * @throws IOException 读取失败
     */
    public static Map<String, Object> parseObject(Path file) throws IOException {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        return asObject(parse(stripBom(content)));
    }

    /**
     * 把解析结果当作对象使用
     *
     * @param value 解析结果
     * @return Map；类型不符时返回可变空 Map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object value) {
        if (value instanceof Map) {
            return (Map<String, Object>) value;
        }
        return new LinkedHashMap<>();
    }

    /**
     * 把解析结果当作数组使用
     *
     * @param value 解析结果
     * @return List；类型不符时返回可变空 List
     */
    @SuppressWarnings("unchecked")
    public static List<Object> asList(Object value) {
        if (value instanceof List) {
            return (List<Object>) value;
        }
        return new ArrayList<>();
    }

    /**
     * 取字符串字段
     *
     * @param object   对象
     * @param key      字段名
     * @param fallback 缺省值
     * @return 字段值；不存在或类型不符时返回缺省值
     */
    public static String string(Map<String, Object> object, String key, String fallback) {
        Object value = object.get(key);
        return (value instanceof String) ? (String) value : fallback;
    }

    /**
     * 取子对象
     *
     * @param object 对象
     * @param key    字段名
     * @return 子对象；不存在时返回空 Map
     */
    public static Map<String, Object> object(Map<String, Object> object, String key) {
        return asObject(object.get(key));
    }

    /**
     * 取数组字段
     *
     * @param object 对象
     * @param key    字段名
     * @return 数组；不存在时返回空 List
     */
    public static List<Object> array(Map<String, Object> object, String key) {
        return asList(object.get(key));
    }

    /**
     * 取整数字段
     *
     * @param object   对象
     * @param key      字段名
     * @param fallback 缺省值
     * @return 字段值；不存在或类型不符时返回缺省值
     */
    public static int integer(Map<String, Object> object, String key, int fallback) {
        Object value = object.get(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        return fallback;
    }

    /**
     * 取布尔字段
     *
     * @param object   对象
     * @param key      字段名
     * @param fallback 缺省值
     * @return 字段值；不存在或类型不符时返回缺省值
     */
    public static boolean bool(Map<String, Object> object, String key, boolean fallback) {
        Object value = object.get(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return fallback;
    }

    // ------------------------------------------------------------------
    // 以下为解析内部实现
    // ------------------------------------------------------------------

    /**
     * 读下一个值
     *
     * @return 解析结果
     */
    private Object readValue() {
        char c = peek();
        switch (c) {
            case '{':
                return readObject();
            case '[':
                return readArray();
            case '"':
                return readString();
            case 't':
                expect("true");
                return Boolean.TRUE;
            case 'f':
                expect("false");
                return Boolean.FALSE;
            case 'n':
                expect("null");
                return null;
            default:
                return readNumber();
        }
    }

    /**
     * 读对象
     *
     * @return 字段有序的 Map
     */
    private Map<String, Object> readObject() {
        Map<String, Object> result = new LinkedHashMap<>();
        pos++; // 跳过 '{'
        skipSpace();
        if (peek() == '}') {
            pos++;
            return result;
        }
        while (true) {
            skipSpace();
            String key = readString();
            skipSpace();
            if (peek() != ':') {
                throw error("对象字段缺少冒号");
            }
            pos++;
            skipSpace();
            result.put(key, readValue());
            skipSpace();
            char c = peek();
            if (c == ',') {
                pos++;
                continue;
            }
            if (c == '}') {
                pos++;
                return result;
            }
            throw error("对象未正确闭合");
        }
    }

    /**
     * 读数组
     *
     * @return List
     */
    private List<Object> readArray() {
        List<Object> result = new ArrayList<>();
        pos++; // 跳过 '['
        skipSpace();
        if (peek() == ']') {
            pos++;
            return result;
        }
        while (true) {
            skipSpace();
            result.add(readValue());
            skipSpace();
            char c = peek();
            if (c == ',') {
                pos++;
                continue;
            }
            if (c == ']') {
                pos++;
                return result;
            }
            throw error("数组未正确闭合");
        }
    }

    /**
     * 读字符串，处理转义与四位十六进制转义
     *
     * @return 字符串内容
     */
    private String readString() {
        if (peek() != '"') {
            throw error("期望字符串");
        }
        pos++;
        StringBuilder sb = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char esc = text.charAt(pos++);
            switch (esc) {
                case '"':  sb.append('"');  break;
                case '\\': sb.append('\\'); break;
                case '/':  sb.append('/');  break;
                case 'b':  sb.append('\b'); break;
                case 'f':  sb.append('\f'); break;
                case 'n':  sb.append('\n'); break;
                case 'r':  sb.append('\r'); break;
                case 't':  sb.append('\t'); break;
                case 'u':
                    // M01-007 修复：反斜杠 u 后不足 4 位或含非法十六进制时，
                    // 不再抛 IndexOutOfBoundsException / NumberFormatException，
                    // 按未知转义保留字面量并容错继续
                    if (pos + 4 <= text.length() && isHex4(text, pos)) {
                        String hex = text.substring(pos, pos + 4);
                        sb.append((char) Integer.parseInt(hex, 16));
                        pos += 4;
                        break;
                    }
                    sb.append('\\').append('u');
                    break;
                default:
                    throw error("未知转义字符: \\" + esc);
            }
        }
        throw error("字符串未闭合");
    }

    /**
     * 连续 4 位是否都是十六进制字符
     *
     * @param text 文本
     * @param start 起始下标（含）
     * @return 是返回 true
     */
    private static boolean isHex4(String text, int start) {
        for (int i = 0; i < 4; i++) {
            char c = text.charAt(start + i);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f') && (c < 'A' || c > 'F')) {
                return false;
            }
        }
        return true;
    }

    /**
     * 读数字
     *
     * @return Double
     */
    private Double readNumber() {
        int start = pos;
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E'
                    || (c >= '0' && c <= '9')) {
                pos++;
            } else {
                break;
            }
        }
        if (start == pos) {
            throw error("期望数字");
        }
        return Double.valueOf(text.substring(start, pos));
    }

    /**
     * 跳过空白
     */
    private void skipSpace() {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
    }

    /**
     * 查看当前字符但不移动位置
     *
     * @return 当前字符；越界返回 '\0'
     */
    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    /**
     * 断言接下来的字面量
     *
     * @param literal 期望字面量
     */
    private void expect(String literal) {
        if (!text.startsWith(literal, pos)) {
            throw error("期望字面量: " + literal);
        }
        pos += literal.length();
    }

    /**
     * 构造解析异常
     *
     * @param message 原因
     * @return 异常对象
     */
    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("JSON 解析失败（位置 " + pos + "）: " + message);
    }

    /**
     * 去掉 UTF-8 BOM，避免第一个字符解析失败
     *
     * @param content 原始文本
     * @return 去掉 BOM 的文本
     */
    private static String stripBom(String content) {
        return content.startsWith("\uFEFF") ? content.substring(1) : content;
    }
}