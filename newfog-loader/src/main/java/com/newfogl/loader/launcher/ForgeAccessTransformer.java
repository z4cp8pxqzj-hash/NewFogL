package com.newfogl.loader.launcher;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * ForgeAccessTransformer - 把 Forge 的 accesstransformer.cfg 应用到基座
 *
 * 文档依据：11 号文档 3.9 节（Access Transformer 优先于 Mixin 与 coremod）、
 *           2.6 节（原版类变换由官方件完成）
 *
 * 职责：
 *   · 读取 Forge 官方产物里的 META-INF/accesstransformer.cfg
 *   · 按规则放宽基座类、字段、方法的访问标志，并按 -f 去掉 final
 *   · 输出新的基座 jar，供审批与共享层使用
 *
 * 不负责：
 *   · Fabric 的 accesswidener（由 AccessTransformer 负责）
 *   · 运行期按模组动态新增的 AT（接入官方 AccessTransformerService 后由它处理）
 *
 * 说明：
 *   · Forge AT 行格式：public|protected|public-f|protected-f <类> [<成员>]
 *   · 成员带括号的是方法，名字与描述符都要匹配；不带括号的是字段
 *   · 读不懂的行计数跳过，不中断，交给日志暴露
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class ForgeAccessTransformer {

    /** 统计 */
    public static final class Stats {
        /** 解析出的类级规则数 */
        public int classRules;
        /** 解析出的成员级规则数 */
        public int memberRules;
        /** 跳过的行数 */
        public int skipped;
        /** 处理过的类数 */
        public int classes;
        /** 访问标志被改动的类数 */
        public int changed;
    }

    /** 一条成员规则 */
    private static final class MemberRule {
        final boolean method;
        final String name;
        final String descriptor;
        final boolean removeFinal;

        MemberRule(boolean method, String name, String descriptor, boolean removeFinal) {
            this.method = method;
            this.name = name;
            this.descriptor = descriptor;
            this.removeFinal = removeFinal;
        }
    }

    /** 一个类的全部规则 */
    private static final class ClassRule {
        boolean publicize;
        boolean removeFinal;
        final List<MemberRule> members = new ArrayList<>();
    }

    private ForgeAccessTransformer() {
    }

    /**
     * 应用 Forge AT
     *
     * @param baseJar 输入基座
     * @param outJar  输出基座
     * @param lines   accesstransformer.cfg 的行
     * @return 统计
     * @throws IOException 读写失败
     */
    public static Stats apply(Path baseJar, Path outJar, List<String> lines)
            throws IOException {
        Stats stats = new Stats();
        Map<String, ClassRule> rules = new HashMap<>();

        if (lines != null) {
            for (String raw : lines) {
                String line = raw == null ? "" : raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\\s+");
                if (parts.length < 2) {
                    stats.skipped++;
                    continue;
                }
                String keyword = parts[0];
                boolean publicize;
                boolean removeFinal;
                if ("public".equals(keyword) || "protected".equals(keyword)) {
                    publicize = true;
                    removeFinal = false;
                } else if ("public-f".equals(keyword) || "protected-f".equals(keyword)) {
                    publicize = true;
                    removeFinal = true;
                } else {
                    stats.skipped++;
                    continue;
                }

                String owner = parts[1].replace('.', '/');
                ClassRule rule = rules.computeIfAbsent(owner, key -> new ClassRule());
                if (parts.length < 3) {
                    rule.publicize = true;
                    rule.removeFinal |= removeFinal;
                    stats.classRules++;
                    continue;
                }

                String member = parts[2];
                int paren = member.indexOf('(');
                if (paren >= 0) {
                    rule.members.add(new MemberRule(true, member.substring(0, paren),
                            member.substring(paren), removeFinal));
                } else {
                    rule.members.add(new MemberRule(false, member, null, removeFinal));
                }
                stats.memberRules++;
            }
        }

        // 先写临时文件再原子替换：Windows 下直接覆盖正在被读的 jar 会失败，
        // 半截文件也会被下一次启动当成有效产物
        Path tmp = outJar.resolveSibling(outJar.getFileName() + ".tmp");
        try (ZipFile zip = new ZipFile(baseJar.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    out.putNextEntry(new ZipEntry(entry.getName()));
                    out.closeEntry();
                    continue;
                }
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                String name = entry.getName();
                if (name.endsWith(".class")) {
                    String internal = name.substring(0, name.length() - ".class".length());
                    stats.classes++;
                    ClassRule rule = rules.get(internal);
                    if (rule != null) {
                        byte[] patched = patch(data, rule);
                        if (patched != null) {
                            data = patched;
                            stats.changed++;
                        }
                    }
                }
                ZipEntry copy = new ZipEntry(name);
                copy.setTime(entry.getTime());
                out.putNextEntry(copy);
                out.write(data);
                out.closeEntry();
            }
        }
        moveInto(tmp, outJar);
        return stats;
    }

    /**
     * 原子替换文件
     *
     * @param tmp    临时文件
     * @param target 目标
     * @throws IOException 移动失败
     */
    private static void moveInto(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 改一个类文件的访问标志
     *
     * @param bytes 原始字节
     * @param rule  该类适用的规则
     * @return 新字节；没有变化返回 null
     */
    private static byte[] patch(byte[] bytes, ClassRule rule) {
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(0);
            boolean[] changed = new boolean[1];
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public void visit(int version, int access, String name, String signature,
                                  String superName, String[] interfaces) {
                    int updated = access;
                    if (rule.publicize) {
                        updated = widen(updated);
                        if (rule.removeFinal) {
                            updated &= ~Opcodes.ACC_FINAL;
                        }
                    }
                    if (updated != access) {
                        changed[0] = true;
                    }
                    super.visit(version, updated, name, signature, superName, interfaces);
                }

                @Override
                public FieldVisitor visitField(int access, String name, String descriptor,
                                               String signature, Object value) {
                    int updated = applyMembers(access, name, descriptor, false, rule);
                    if (updated != access) {
                        changed[0] = true;
                    }
                    return super.visitField(updated, name, descriptor, signature, value);
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                 String signature, String[] exceptions) {
                    int updated = applyMembers(access, name, descriptor, true, rule);
                    if (updated != access) {
                        changed[0] = true;
                    }
                    return super.visitMethod(updated, name, descriptor, signature, exceptions);
                }
            }, 0);
            return changed[0] ? writer.toByteArray() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 成员访问标志按规则放宽
     *
     * @param access     原访问标志
     * @param name       成员名
     * @param descriptor 描述符
     * @param method     是否方法
     * @param rule       类规则
     * @return 新访问标志
     */
    private static int applyMembers(int access, String name, String descriptor,
                                    boolean method, ClassRule rule) {
        int updated = access;
        for (MemberRule member : rule.members) {
            if (member.method != method || !member.name.equals(name)) {
                continue;
            }
            if (member.descriptor != null && !member.descriptor.equals(descriptor)) {
                continue;
            }
            updated = widen(updated);
            if (member.removeFinal) {
                updated &= ~Opcodes.ACC_FINAL;
            }
        }
        return updated;
    }

    /**
     * 放宽为 public
     *
     * @param access 原访问标志
     * @return 新访问标志
     */
    private static int widen(int access) {
        return (access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
    }

    /**
     * 读 Forge AT 文本
     *
     * @param universalJar Forge universal jar
     * @return 行列表；没有该文件返回空列表
     * @throws IOException 读取失败
     */
    public static List<String> readRules(Path universalJar) throws IOException {
        List<String> lines = new ArrayList<>();
        if (universalJar == null || !Files.isRegularFile(universalJar)) {
            return lines;
        }
        try (ZipFile zip = new ZipFile(universalJar.toFile())) {
            ZipEntry entry = zip.getEntry("META-INF/accesstransformer.cfg");
            if (entry == null) {
                return lines;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String line : text.split("\n", -1)) {
                    lines.add(line);
                }
            }
        }
        return lines;
    }
}
