package com.newfogl.loader.approval;

import java.util.ArrayList;
import java.util.List;

/**
 * MixinTargetReader - 从 class 字节读 @Mixin 的目标类
 *
 * 文档依据：11 号文档 3.3 节（转换请求的目标名统一）、Mixin 的 @Mixin 注解契约、
 *           JVMS 4.7.16.1（element_value 结构）
 *
 * 职责：
 *   · 解析类文件里的类级运行时注解，取出 @Mixin 的 value（类字面量）与 targets（字符串）
 *   · 统一成内部名（net/minecraft/class_310 这种形式）
 *
 * 不负责：
 *   · 读取 mixin 配置文件（由 MixinConfigParser 负责）
 *   · 名字空间换算（由调用方用 NameMapper 完成）
 *   · 注解的其余字段（remap、priority 等与目标无关）
 *
 * 为什么不用 ASM：
 *   · 扫描只读一个注解，按 JVMS 结构走游标足够；
 *   · 引入 ASM 会把第三方依赖提前压到预检阶段。
 *
 * 说明：
 *   · 同时读 RuntimeVisibleAnnotations 与 RuntimeInvisibleAnnotations：
 *     @Mixin 是 CLASS 保留，实际落在后者
 *   · 不认识的 element_value 标签按结构跳过，保证游标不跑偏
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinTargetReader {

    /** @Mixin 注解的类型描述符 */
    public static final String MIXIN_DESCRIPTOR = "Lorg/spongepowered/asm/mixin/Mixin;";

    /** 类级注解属性名：运行时可见 */
    private static final String RUNTIME_VISIBLE_ANNOTATIONS = "RuntimeVisibleAnnotations";

    /**
     * 类级注解属性名：运行时不可见
     *
     * @Mixin 的保留策略是 CLASS，javac 会把它写进 RuntimeInvisibleAnnotations，
     * 只读 Visible 会把全部混入类误判成"没有注解"。
     */
    private static final String RUNTIME_INVISIBLE_ANNOTATIONS = "RuntimeInvisibleAnnotations";

    private MixinTargetReader() {
    }

    /**
     * 读取结果
     */
    public static final class Result {

        /** 类上是否有 @Mixin 注解 */
        public final boolean annotated;
        /** 目标类内部名，已去重并保持声明顺序 */
        public final List<String> targets;

        Result(boolean annotated, List<String> targets) {
            this.annotated = annotated;
            this.targets = List.copyOf(targets);
        }
    }

    /**
     * 读一个类的 @Mixin 目标
     *
     * @param data 类字节
     * @return 结果；字节格式不认识时返回"无注解"
     */
    public static Result read(byte[] data) {
        try {
            return parse(data);
        } catch (RuntimeException e) {
            // 越界、未知结构都在这里兜住：按"读不到目标"处理，由调用方计入未解析
            return new Result(false, List.of());
        }
    }

    /**
     * 解析主流程
     *
     * @param data 类字节
     * @return 结果
     */
    private static Result parse(byte[] data) {
        Cursor cursor = new Cursor(data);
        if (cursor.u4() != 0xCAFEBABE) {
            return new Result(false, List.of());
        }
        cursor.skip(4);

        int cpCount = cursor.u2();
        String[] utf8 = new String[cpCount];
        int index = 1;
        while (index < cpCount) {
            int tag = cursor.u1();
            switch (tag) {
                case 1:
                    utf8[index] = cursor.string(cursor.u2());
                    break;
                case 7:
                    cursor.u2();
                    break;
                case 8:
                    cursor.u2();
                    break;
                case 3:
                case 4:
                    cursor.skip(4);
                    break;
                case 5:
                case 6:
                    cursor.skip(8);
                    index += 2;
                    continue;
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    cursor.skip(4);
                    break;
                case 15:
                    cursor.skip(3);
                    break;
                case 16:
                case 19:
                case 20:
                    cursor.u2();
                    break;
                default:
                    return new Result(false, List.of());
            }
            index++;
        }

        cursor.u2();                                  // access_flags
        cursor.u2();                                  // this_class
        cursor.u2();                                  // super_class
        int interfaces = cursor.u2();
        cursor.skip(interfaces * 2);

        skipMembers(cursor);                          // 字段
        skipMembers(cursor);                          // 方法

        boolean annotated = false;
        List<String> targets = new ArrayList<>();

        int attributes = cursor.u2();
        for (int i = 0; i < attributes; i++) {
            String name = text(utf8, cursor.u2());
            int length = cursor.u4();
            int end = cursor.position() + length;
            if (RUNTIME_VISIBLE_ANNOTATIONS.equals(name)
                    || RUNTIME_INVISIBLE_ANNOTATIONS.equals(name)) {
                annotated |= readAnnotations(cursor.fork(end), utf8, targets);
            }
            cursor.skipTo(end);
        }

        return new Result(annotated, dedupe(targets));
    }

    /**
     * 跳过字段表或方法表
     *
     * @param cursor 游标
     */
    private static void skipMembers(Cursor cursor) {
        int count = cursor.u2();
        for (int i = 0; i < count; i++) {
            cursor.skip(6);                           // access_flags / name_index / descriptor_index
            skipAttributes(cursor);
        }
    }

    /**
     * 跳过属性表
     *
     * @param cursor 游标
     */
    private static void skipAttributes(Cursor cursor) {
        int count = cursor.u2();
        for (int i = 0; i < count; i++) {
            cursor.u2();
            int length = cursor.u4();
            cursor.skip(length);
        }
    }

    /**
     * 读注解表，挑出 @Mixin 并收集目标
     *
     * @param cursor  限定在属性长度内的游标
     * @param utf8    常量池 Utf8
     * @param targets 输出：目标类内部名
     * @return 是否出现过 @Mixin
     */
    private static boolean readAnnotations(Cursor cursor, String[] utf8,
                                           List<String> targets) {
        boolean annotated = false;
        int count = cursor.u2();
        for (int i = 0; i < count; i++) {
            String type = text(utf8, cursor.u2());
            int pairs = cursor.u2();
            boolean isMixin = MIXIN_DESCRIPTOR.equals(type);
            for (int p = 0; p < pairs; p++) {
                String element = text(utf8, cursor.u2());
                Object value = readElementValue(cursor, utf8);
                if (!isMixin) {
                    continue;
                }
                annotated = true;
                if ("value".equals(element)) {
                    collectClassTargets(value, targets);
                } else if ("targets".equals(element)) {
                    collectStringTargets(value, targets);
                }
            }
        }
        return annotated;
    }

    /**
     * 读一个 element_value
     *
     * 只解释与目标有关的标签：s（字符串）、c（类字面量）、[（数组）；
     * 其余按结构跳过并返回 null，保证下一个元素从正确位置开始。
     *
     * @param cursor 游标
     * @param utf8   常量池 Utf8
     * @return 字符串、类描述符或 List；无关标签返回 null
     */
    private static Object readElementValue(Cursor cursor, String[] utf8) {
        int tag = cursor.u1();
        switch (tag) {
            case 's':
                return text(utf8, cursor.u2());
            case 'c':
                // JVMS 4.7.16.1：'c' 的 const_value_index 指向 Utf8 里的类描述符，
                // 不是 CONSTANT_Class_info
                return text(utf8, cursor.u2());
            case 'e':
                cursor.u2();
                cursor.u2();
                return null;
            case '@':
                skipAnnotation(cursor, utf8);
                return null;
            case '[':
                int count = cursor.u2();
                List<Object> values = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    values.add(readElementValue(cursor, utf8));
                }
                return values;
            default:
                // B C D F I J S Z 都是两个字节的常量池下标
                cursor.u2();
                return null;
        }
    }

    /**
     * 跳过一个嵌套注解
     *
     * @param cursor 游标
     * @param utf8   常量池 Utf8
     */
    private static void skipAnnotation(Cursor cursor, String[] utf8) {
        cursor.u2();
        int pairs = cursor.u2();
        for (int i = 0; i < pairs; i++) {
            cursor.u2();
            readElementValue(cursor, utf8);
        }
    }

    /**
     * 收集类字面量目标
     *
     * @param value   element_value 结果
     * @param targets 输出
     */
    private static void collectClassTargets(Object value, List<String> targets) {
        if (value instanceof String) {
            addClassDescriptor((String) value, targets);
            return;
        }
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (item instanceof String) {
                    addClassDescriptor((String) item, targets);
                }
            }
        }
    }

    /**
     * 收集字符串形式的目标
     *
     * @param value   element_value 结果
     * @param targets 输出
     */
    private static void collectStringTargets(Object value, List<String> targets) {
        if (value instanceof String) {
            addDotted((String) value, targets);
            return;
        }
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (item instanceof String) {
                    addDotted((String) item, targets);
                }
            }
        }
    }

    /**
     * 把类字面量描述符转成内部名
     *
     * @param descriptor 形如 Lnet/minecraft/class_310;
     * @param targets    输出
     */
    private static void addClassDescriptor(String descriptor, List<String> targets) {
        if (descriptor == null || descriptor.length() < 3
                || descriptor.charAt(0) != 'L' || descriptor.charAt(descriptor.length() - 1) != ';') {
            return;
        }
        String name = descriptor.substring(1, descriptor.length() - 1);
        if (!name.isEmpty()) {
            targets.add(name);
        }
    }

    /**
     * 把点分隔的名字转成内部名
     *
     * targets 字符串按 Mixin 的约定用点分隔，内部类用 $；
     * 转成内部名后直接当类名用，replace 只影响包分隔符。
     *
     * @param dotted  形如 net.minecraft.client.Minecraft
     * @param targets 输出
     */
    private static void addDotted(String dotted, List<String> targets) {
        if (dotted == null || dotted.isEmpty()) {
            return;
        }
        targets.add(dotted.replace('.', '/'));
    }

    /**
     * 去重并保持顺序
     *
     * @param values 原列表
     * @return 去重后的列表
     */
    private static List<String> dedupe(List<String> values) {
        List<String> result = new ArrayList<>(values.size());
        for (String value : values) {
            if (!result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    /**
     * 取常量池 Utf8 文本
     *
     * @param utf8  常量池
     * @param index 下标
     * @return 文本；无效下标返回空串
     */
    private static String text(String[] utf8, int index) {
        if (index <= 0 || index >= utf8.length || utf8[index] == null) {
            return "";
        }
        return utf8[index];
    }

    /**
     * 字节读取游标
     */
    private static final class Cursor {

        private final byte[] data;
        private final int limit;
        private int pos;

        Cursor(byte[] data) {
            this(data, 0, data.length);
        }

        private Cursor(byte[] data, int pos, int limit) {
            this.data = data;
            this.pos = pos;
            this.limit = limit;
        }

        /**
         * 限定一个子区间的游标
         *
         * @param end 结束位置（不含）
         * @return 子游标
         */
        Cursor fork(int end) {
            int safeEnd = Math.min(end, limit);
            Cursor child = new Cursor(data, pos, safeEnd);
            return child;
        }

        int position() {
            return pos;
        }

        void skipTo(int target) {
            pos = Math.min(target, limit);
        }

        int u1() {
            check(1);
            return data[pos++] & 0xFF;
        }

        int u2() {
            check(2);
            int value = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return value;
        }

        int u4() {
            check(4);
            int value = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            return value;
        }

        void skip(int count) {
            check(count);
            pos += count;
        }

        String string(int length) {
            check(length);
            String value = new String(data, pos, length, java.nio.charset.StandardCharsets.UTF_8);
            pos += length;
            return value;
        }

        /**
         * 越界检查
         *
         * @param count 需要的字节数
         */
        private void check(int count) {
            if (count < 0 || pos + count > limit) {
                throw new IndexOutOfBoundsException("类文件越界");
            }
        }
    }
}
