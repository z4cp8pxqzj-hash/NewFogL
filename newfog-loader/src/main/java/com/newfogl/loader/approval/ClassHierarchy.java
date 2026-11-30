package com.newfogl.loader.approval;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ClassHierarchy - 类层级与成员解析
 *
 * 文档依据：JVMS 5.4.3.2（字段解析）、5.4.3.3（方法解析）、
 *           11 号文档 3.3 节（目标名统一，目标可能来自父类）
 *
 * 职责：
 *   · 从一个 jar 读出每个类的父类、接口、字段与方法
 *   · 按 JVM 规范的顺序解析成员：本类 → 直接接口（递归）→ 父类（递归）
 *
 * 不负责：
 *   · 命名空间换算（调用方负责先把名字统一）
 *   · 改写字节码
 *
 * 被依赖：
 *   · NamespaceMapper - accesswidener 里的目标在父类时用它找声明类
 *   · ClassHierarchySelfTest - 离线验证
 *
 * 为什么不能只查声明类：
 *   accesswidener / access transformer 的目标成员可以声明在父类或接口上。
 *   JVM 规范要求按"本类 → 接口 → 父类"的固定顺序解析，不按这个顺序就会
 *   把"父类的成员"误判成"不存在"，从而丢弃本来合法的访问转换。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ClassHierarchy {

    /** 一个类的层级信息 */
    public static final class Node {
        /** 父类内部名；Object 或缺失时为 null */
        public final String superName;
        /** 直接接口内部名 */
        public final List<String> interfaces;
        /** 字段，键为 名字:描述符 */
        public final Set<String> fields;
        /** 方法，键为 名字:描述符 */
        public final Set<String> methods;
        /** 是否接口，取自 access_flags 的 ACC_INTERFACE */
        public final boolean isInterface;

        Node(String superName, List<String> interfaces,
             Set<String> fields, Set<String> methods, boolean isInterface) {
            this.superName = superName;
            this.interfaces = interfaces;
            this.fields = fields;
            this.methods = methods;
            this.isInterface = isInterface;
        }
    }

    private ClassHierarchy() {
    }

    /**
     * 从一个 jar 建层级表
     *
     * @param jar 基线 jar
     * @return 类内部名 → 层级信息
     * @throws IOException 读取失败
     */
    public static Map<String, Node> load(Path jar) throws IOException {
        Map<String, Node> table = new LinkedHashMap<>();

        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                String name = entry.getName()
                        .substring(0, entry.getName().length() - ".class".length());
                Node node = parse(data);
                if (node != null) {
                    table.put(name, node);
                }
            }
        }
        return table;
    }

    /**
     * 解析字段的声明类
     *
     * @param table 层级表
     * @param owner 起始类内部名
     * @param name  字段名
     * @param desc  描述符
     * @return 声明该字段的类内部名；解析不到返回 null
     */
    public static String resolveField(Map<String, Node> table, String owner,
                                      String name, String desc) {
        return resolve(table, owner, "F", name + ':' + desc);
    }

    /**
     * 解析方法的声明类
     *
     * @param table 层级表
     * @param owner 起始类内部名
     * @param name  方法名
     * @param desc  描述符
     * @return 声明该方法的类内部名；解析不到返回 null
     */
    public static String resolveMethod(Map<String, Node> table, String owner,
                                       String name, String desc) {
        return resolve(table, owner, "M", name + ':' + desc);
    }

    /**
     * 按 JVMS 5.4.3.2 / 5.4.3.3 的顺序解析成员
     *
     * 两种成员顺序不同，不能共用一套：
     *   · 字段：本类 → 直接接口（递归）→ 父类（递归）
     *   · 方法：本类 → 父类链（递归）→ 接口
     * 用栈实现，先压的成员类型后访问；用 visited 防接口环。
     *
     * 说明：接口之间的访问顺序按栈序确定，不做"最具体方法"的进一步筛选。
     * 调用方只需要知道"哪个类声明了它"，不需要选出唯一实现。
     *
     * @param table   层级表
     * @param owner   起始类
     * @param kind    F 字段 / M 方法
     * @param key     名字:描述符
     * @return 声明类；解析不到返回 null
     */
    private static String resolve(Map<String, Node> table, String owner,
                                  String kind, String key) {
        Set<String> visited = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>();
        stack.push(owner);

        while (!stack.isEmpty()) {
            String current = stack.pop();
            if (!visited.add(current)) {
                continue;
            }
            Node node = table.get(current);
            if (node == null) {
                continue;
            }
            Set<String> members = "F".equals(kind) ? node.fields : node.methods;
            if (members.contains(key)) {
                return current;
            }
            if ("F".equals(kind)) {
                // 字段：父类最后访问，接口优先
                if (node.superName != null) {
                    stack.push(node.superName);
                }
                for (int i = node.interfaces.size() - 1; i >= 0; i--) {
                    stack.push(node.interfaces.get(i));
                }
            } else {
                // 方法：接口最后访问，父类链优先
                for (int i = node.interfaces.size() - 1; i >= 0; i--) {
                    stack.push(node.interfaces.get(i));
                }
                if (node.superName != null) {
                    stack.push(node.superName);
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // class 文件解析
    // ------------------------------------------------------------------

    /**
     * 解析一个类的层级信息
     *
     * @param data 类字节
     * @return 层级信息；格式不认识返回 null
     */
    private static Node parse(byte[] data) {
        try {
            Reader r = new Reader(data);
            if (r.u4() != 0xCAFEBABE) {
                return null;
            }
            r.skip(4);

            int cpCount = r.u2();
            String[] utf8 = new String[cpCount];
            // CONSTANT_Class_info 只有 name_index，名字本身还在另一个 Utf8 项里
            int[] classNames = new int[cpCount];
            int index = 1;
            while (index < cpCount) {
                int tag = r.u1();
                switch (tag) {
                    case 1:
                        int length = r.u2();
                        utf8[index] = r.string(length);
                        break;
                    case 7:
                        classNames[index] = r.u2();
                        break;
                    case 8:
                        r.u2();
                        break;
                    case 3:
                    case 4:
                        r.skip(4);
                        break;
                    case 5:
                    case 6:
                        r.skip(8);
                        index += 2;
                        continue;
                    case 16:
                    case 19:
                    case 20:
                        r.u2();
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        r.skip(4);
                        break;
                    case 15:
                        r.skip(3);
                        break;
                    default:
                        return null;
                }
                index++;
            }

            int accessFlags = r.u2();
            String thisClass = className(utf8, classNames, r.u2());
            String superClass = className(utf8, classNames, r.u2());

            int interfaces = r.u2();
            List<String> interfaceNames = new ArrayList<>(interfaces);
            for (int i = 0; i < interfaces; i++) {
                interfaceNames.add(className(utf8, classNames, r.u2()));
            }

            Set<String> fields = new HashSet<>();
            int fieldCount = r.u2();
            for (int i = 0; i < fieldCount; i++) {
                r.u2();
                String name = text(utf8, r.u2());
                String desc = text(utf8, r.u2());
                fields.add(name + ':' + desc);
                r.skipAttributes();
            }

            Set<String> methods = new HashSet<>();
            int methodCount = r.u2();
            for (int i = 0; i < methodCount; i++) {
                r.u2();
                String name = text(utf8, r.u2());
                String desc = text(utf8, r.u2());
                methods.add(name + ':' + desc);
                r.skipAttributes();
            }

            if (thisClass.isEmpty()) {
                return null;
            }
            // java/lang/Object 没有父类
            String superName = superClass.isEmpty() ? null : superClass;
            return new Node(superName, interfaceNames, fields, methods,
                    (accessFlags & 0x0200) != 0);

        } catch (RuntimeException e) {
            // 越界、未知常量池标签等都在这里兜住：坏类按"不认识"处理
            return null;
        }
    }

    /**
     * 取常量池 Class 项指向的类内部名
     *
     * 依据 JVMS 4.4.1：CONSTANT_Class_info 的 name_index 指向 Utf8 项，
     * 不能拿 Class 项自身下标直接查 Utf8 表。
     *
     * @param utf8       Utf8 表
     * @param classNames Class 项 → Utf8 下标
     * @param index      Class 项下标
     * @return 类内部名；无效下标返回空串
     */
    private static String className(String[] utf8, int[] classNames, int index) {
        if (index <= 0 || index >= classNames.length) {
            return "";
        }
        return text(utf8, classNames[index]);
    }

    /**
     * 取常量池 Utf8 文本
     *
     * @param utf8  常量池
     * @param index 下标
     * @return 文本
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
    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            this.data = data;
        }

        int u1() {
            return data[pos++] & 0xFF;
        }

        int u2() {
            int v = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        int u4() {
            int v = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        void skip(int n) {
            pos += n;
        }

        String string(int length) {
            String s = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return s;
        }

        /** 跳过属性表 */
        void skipAttributes() {
            int count = u2();
            for (int i = 0; i < count; i++) {
                u2();
                int length = u4();
                pos += length;
            }
        }
    }
}
