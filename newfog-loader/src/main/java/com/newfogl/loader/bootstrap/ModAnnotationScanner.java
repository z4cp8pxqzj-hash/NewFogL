package com.newfogl.loader.bootstrap;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;

/**
 * ModAnnotationScanner - 扫描 class 文件里的 @Mod 注解
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、B5 阶段（Forge 兼容层）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *
 * 职责：
 *   · 判断一个 class 文件是否被 Forge / NeoForge 的 @Mod 注解标注
 *   · 只读类级别 RuntimeVisibleAnnotations 属性，不解析字节码正文
 *
 * 不负责：
 *   · 读取 jar（由 ModDiscovery 负责）
 *   · 实例化模组（由 ModDiscovery 负责）
 *   · 注解参数内容（只关心注解类型，不看 modId 等字段）
 *
 * 依赖：
 *   · 无第三方依赖，只用 JDK 的 DataInputStream
 *
 * 被依赖：
 *   · ModDiscovery - 判定 Forge / NeoForge 模组的入口类
 *
 * 为什么需要：
 *   · Forge 与 NeoForge 的 mods.toml 只声明 modId，入口类靠 @Mod 注解
 *   · 不扫注解就只能报"发现模组"却没有入口，模组永远初始化不了
 *
 * 支持的注解描述符：
 *   · Lnet/minecraftforge/fml/common/Mod;   Forge
 *   · Lnet/neoforged/fml/common/Mod;        NeoForge 1.20.1
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ModAnnotationScanner {

    /** 两家加载器 @Mod 注解的描述符 */
    private static final String[] MOD_DESCRIPTORS = {
            "Lnet/minecraftforge/fml/common/Mod;",
            "Lnet/neoforged/fml/common/Mod;"
    };

    /** 常量池 Utf8 标签，数值取自 JVMS 4.4 常量池标签表 */
    private static final int TAG_UTF8 = 1;

    /** 其余常量池标签：数值取自 JVMS 4.4 常量池标签表 */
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

    private ModAnnotationScanner() {
    }

    /**
     * 判断 class 字节里有没有 @Mod 注解
     *
     * 文档依据：11 号文档 3.1 节（共享层与环境层）、B5 阶段（Forge 兼容层）
     *
     * 任何格式异常都按"没有"处理：模组读坏了不该拖垮启动
     *
     * @param classBytes class 文件字节
     * @return 有 @Mod 注解返回 true
     */
    public static boolean hasModAnnotation(byte[] classBytes) {
        if (classBytes == null || classBytes.length < 10) {
            return false;
        }

        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(classBytes));
            if (in.readInt() != 0xCAFEBABE) {
                return false;
            }
            in.readUnsignedShort();  // minor
            in.readUnsignedShort();  // major

            String[] utf8 = readConstantPool(in);
            if (utf8 == null) {
                return false;
            }

            in.readUnsignedShort();  // access_flags
            in.readUnsignedShort();  // this_class
            in.readUnsignedShort();  // super_class

            int interfaces = in.readUnsignedShort();
            skip(in, interfaces * 2L);

            skipMembers(in);
            skipMembers(in);

            return scanClassAttributes(in, utf8);

        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * 读常量池，只保留 Utf8
     *
     * @param in 输入流
     * @return 下标即可取出 Utf8 文本的数组；格式不认识时返回 null
     * @throws IOException 读取失败
     */
    private static String[] readConstantPool(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        String[] utf8 = new String[count];

        int index = 1;
        while (index < count) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case TAG_UTF8:
                    utf8[index] = in.readUTF();
                    break;
                case TAG_INTEGER:
                case TAG_FLOAT:
                    skip(in, 4);
                    break;
                case TAG_LONG:
                case TAG_DOUBLE:
                    skip(in, 8);
                    // 长整型与双精度占两个槽位，下一号索引不可用
                    index += 2;
                    continue;
                case TAG_CLASS:
                case TAG_STRING:
                case TAG_METHOD_TYPE:
                case TAG_MODULE:
                case TAG_PACKAGE:
                    skip(in, 2);
                    break;
                case TAG_FIELDREF:
                case TAG_METHODREF:
                case TAG_INTERFACE_METHODREF:
                case TAG_NAME_AND_TYPE:
                case TAG_DYNAMIC:
                case TAG_INVOKE_DYNAMIC:
                    skip(in, 4);
                    break;
                case TAG_METHOD_HANDLE:
                    skip(in, 3);
                    break;
                default:
                    return null;
            }
            index++;
        }
        return utf8;
    }

    /**
     * 跳过字段或方法表
     *
     * @param in 输入流
     * @throws IOException 读取失败
     */
    private static void skipMembers(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            in.readUnsignedShort();  // access_flags
            in.readUnsignedShort();  // name_index
            in.readUnsignedShort();  // descriptor_index
            int attributes = in.readUnsignedShort();
            for (int j = 0; j < attributes; j++) {
                in.readUnsignedShort();  // attribute_name_index
                long length = in.readInt();
                skip(in, length);
            }
        }
    }

    /**
     * 在类属性里找 RuntimeVisibleAnnotations
     *
     * @param in   输入流
     * @param utf8 常量池 Utf8
     * @return 找到 @Mod 返回 true
     * @throws IOException 读取失败
     */
    private static boolean scanClassAttributes(DataInputStream in,
                                               String[] utf8) throws IOException {
        int attributes = in.readUnsignedShort();
        for (int i = 0; i < attributes; i++) {
            int nameIndex = in.readUnsignedShort();
            long length = in.readInt();
            String name = textAt(utf8, nameIndex);
            if ("RuntimeVisibleAnnotations".equals(name)) {
                return scanAnnotations(in, utf8);
            }
            skip(in, length);
        }
        return false;
    }

    /**
     * 读注解表，判断有没有 @Mod
     *
     * @param in   输入流
     * @param utf8 常量池 Utf8
     * @return 找到返回 true
     * @throws IOException 读取失败
     */
    private static boolean scanAnnotations(DataInputStream in,
                                           String[] utf8) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            int typeIndex = in.readUnsignedShort();
            String type = textAt(utf8, typeIndex);
            for (String descriptor : MOD_DESCRIPTORS) {
                if (descriptor.equals(type)) {
                    return true;
                }
            }

            int pairs = in.readUnsignedShort();
            for (int j = 0; j < pairs; j++) {
                in.readUnsignedShort();  // element_name_index
                skipElementValue(in);
            }
        }
        return false;
    }

    /**
     * 跳过一个 element_value
     *
     * 注解值可以嵌套（数组、注解），按标签递归跳过
     *
     * @param in 输入流
     * @throws IOException 读取失败
     */
    private static void skipElementValue(DataInputStream in) throws IOException {
        int tag = in.readUnsignedByte();
        switch (tag) {
            case 'B':
            case 'C':
            case 'D':
            case 'F':
            case 'I':
            case 'J':
            case 'S':
            case 'Z':
            case 's':
            case 'c':
                skip(in, 2);
                break;
            case 'e':
                skip(in, 4);
                break;
            case '@':
                in.readUnsignedShort();
                int pairs = in.readUnsignedShort();
                for (int i = 0; i < pairs; i++) {
                    in.readUnsignedShort();
                    skipElementValue(in);
                }
                break;
            case '[':
                int length = in.readUnsignedShort();
                for (int i = 0; i < length; i++) {
                    skipElementValue(in);
                }
                break;
            default:
                throw new IOException("未知注解值标签: " + tag);
        }
    }

    /**
     * 跳过若干字节
     *
     * @param in     输入流
     * @param length 字节数
     * @throws IOException 读取失败
     */
    private static void skip(DataInputStream in, long length) throws IOException {
        long remaining = length;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                throw new IOException("跳过的字节数不足");
            }
            remaining -= skipped;
        }
    }

    /**
     * 取常量池 Utf8 文本
     *
     * @param utf8  常量池
     * @param index 下标
     * @return 文本；下标无效返回空串
     */
    private static String textAt(String[] utf8, int index) {
        if (utf8 == null || index <= 0 || index >= utf8.length) {
            return "";
        }
        String text = utf8[index];
        return text == null ? "" : text;
    }
}
