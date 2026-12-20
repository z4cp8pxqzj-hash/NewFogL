package com.newfogl.loader.approval;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * MixinInjectionReader - 读方法级 Mixin 修改点
 *
 * 文档依据：11 号文档 3.3 节（转换请求）、3.4 节（冲突检测）
 *
 * 职责：
 *   · 从混入类字节里读出 @Inject / @Redirect / @Overwrite 等修改
 *   · 提取目标方法、注入位置，并对注入方法体做规范化哈希
 *
 * 不负责：
 *   · 目标类解析（由 MixinTargetReader 负责）
 *   · 冲突裁决（由 ConflictDetector 负责）
 *
 * 为什么用 ASM：
 *   · 需要逐条指令读取方法体，手写指令长度表容易漏边界；
 *   · ASM 已经在 loader jar 里（Mixin 引擎依赖），不需要新增依赖。
 *
 * 哈希口径：
 *   · 只记录 opcode 与规范化后的操作数（类名/字段/方法/常量），
 *     不记录常量池下标、行号、栈帧、局部变量表
 *   · 两个模组写入完全相同的逻辑时哈希相同；不同逻辑哈希不同
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinInjectionReader {

    /** 会修改目标方法体的注解描述符 */
    private static final Set<String> MUTATORS = Set.of(
            "Lorg/spongepowered/asm/mixin/injection/Inject;",
            "Lorg/spongepowered/asm/mixin/injection/Redirect;",
            "Lorg/spongepowered/asm/mixin/Overwrite;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyArgs;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyConstant;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;"
    );

    private MixinInjectionReader() {
    }

    /**
     * 读取一个混入类的全部修改点
     *
     * @param data        类字节
     * @param modId       提出修改的模组
     * @param loader      所属加载器
     * @param mixinClass  混入类内部名
     * @param targetClass 目标类内部名（已统一命名空间）
     * @return 修改点列表；字节不可读时返回空
     */
    public static List<MixinInjection> read(byte[] data, String modId, String loader,
                                            String mixinClass, String targetClass) {
        if (data == null || data.length == 0
                || targetClass == null || targetClass.isEmpty()) {
            return List.of();
        }

        List<MixinInjection> result = new ArrayList<>();
        try {
            new ClassReader(data).accept(new ClassVisitor(Opcodes.ASM9) {
                private int priority = 1000;

                @Override
                public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                    if (!"Lorg/spongepowered/asm/mixin/Mixin;".equals(desc)) {
                        return null;
                    }
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(String name, Object value) {
                            if ("priority".equals(name) && value instanceof Integer) {
                                priority = (Integer) value;
                            }
                        }
                    };
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                 String signature, String[] exceptions) {
                    final int classPriority = priority;
                    List<Pending> pendings = new ArrayList<>();
                    CodeCollector code = new CodeCollector();
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                            if (!MUTATORS.contains(desc)) {
                                return null;
                            }
                            Pending pending = new Pending(desc, name, descriptor);
                            pendings.add(pending);
                            return annotationVisitor(pending);
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            code.op(opcode);
                        }

                        @Override
                        public void visitIntInsn(int opcode, int operand) {
                            code.text(opcode).text(':').text(operand);
                        }

                        @Override
                        public void visitVarInsn(int opcode, int var) {
                            code.text(opcode).text(':').text(var);
                        }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            code.text(opcode).text(':').text(type);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner,
                                                   String fieldName, String fieldDesc) {
                            code.text(opcode).text(':').text(owner).text('.')
                                    .text(fieldName).text(fieldDesc);
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String methodName,
                                                    String methodDesc, boolean itf) {
                            code.text(opcode).text(':').text(owner).text('.')
                                    .text(methodName).text(methodDesc);
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String indyName, String indyDesc,
                                                           Handle bsm, Object... args) {
                            code.text("indy:").text(indyName).text(indyDesc);
                        }

                        @Override
                        public void visitJumpInsn(int opcode, Label label) {
                            // 标签偏移在不同编译产物里不稳定，只记录跳转类型
                            code.text(opcode);
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            code.text("ldc:").text(String.valueOf(value));
                        }

                        @Override
                        public void visitIincInsn(int var, int increment) {
                            code.text("iinc:").text(var).text(':').text(increment);
                        }

                        @Override
                        public void visitTableSwitchInsn(int min, int max, Label dflt,
                                                         Label... labels) {
                            code.text("tswitch:").text(min).text(':').text(max);
                        }

                        @Override
                        public void visitLookupSwitchInsn(Label dflt, int[] keys,
                                                          Label... labels) {
                            code.text("lswitch:").text(Arrays.toString(keys));
                        }

                        @Override
                        public void visitMultiANewArrayInsn(String desc, int dims) {
                            code.text("multianewarray:").text(desc).text(':').text(dims);
                        }

                        @Override
                        public void visitEnd() {
                            String hash = code.hash();
                            for (Pending pending : pendings) {
                                collect(result, pending, hash, modId, loader,
                                        mixinClass, targetClass, classPriority);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            // M06-012 修复：半成品不再静默——已读到的注入点仍然有效返回，
            // 但解析失败必须可见（原因 + 已收集数），否则这个混入类的
            // 冲突检测与审批名单会带着看不见的缺口继续走
            System.err.println("[NewFog] 警告: 混入类解析中断，按部分结果登记: "
                    + mixinClass + " → " + targetClass
                    + "（已收集 " + result.size() + " 个修改点，原因: " + e + "）");
            return result;
        }
        return result;
    }

    /**
     * 把一条待定注解转成修改点
     *
     * @param result      输出
     * @param pending     注解读取结果
     * @param hash        方法体规范化哈希
     * @param modId       模组
     * @param loader      加载器
     * @param mixinClass  混入类
     * @param targetClass 目标类
     * @param priority    类级 priority
     */
    private static void collect(List<MixinInjection> result, Pending pending, String hash,
                                String modId, String loader,
                                String mixinClass, String targetClass, int priority) {
        String kind = pending.kind();
        // @Overwrite 不改 @Inject 的 method 字段，目标就是被覆盖的方法本身
        if (pending.methods.isEmpty()) {
            if ("Overwrite".equals(kind)) {
                result.add(new MixinInjection(modId, loader, mixinClass, targetClass,
                        pending.name + pending.descriptor, kind, "OVERWRITE", hash, priority));
            }
            return;
        }

        // M06-011：注入点不再只留最后一个 @At——无 @At 时按 DEFAULT，
        // 多 @At 时按"方法 × 注入点"全部展开登记，冲突检测与审批名单
        // 不再漏计注入点
        // 显式类型参数：否则 List.of(new String[]{...}) 会被推成 List<String>，
        // 与 pending.ats（List<String[]>）在三元里无法归并
        List<String[]> ats = pending.ats.isEmpty()
                ? List.<String[]>of(new String[]{"", ""}) : pending.ats;
        for (String method : pending.methods) {
            for (String[] at : ats) {
                String point = at[0].isEmpty() ? "DEFAULT" : at[0];
                if (at[1] != null && !at[1].isEmpty()) {
                    point = point + ':' + at[1];
                }
                result.add(new MixinInjection(modId, loader, mixinClass, targetClass,
                        method, kind, point, hash, priority));
            }
        }
    }

    /**
     * 读修改类注解的属性
     *
     * @param pending 待定修改
     * @return 注解访问器
     */
    private static AnnotationVisitor annotationVisitor(Pending pending) {
        return new AnnotationVisitor(Opcodes.ASM9) {
            @Override
            public void visit(String name, Object value) {
                if ("method".equals(name)) {
                    pending.methods.add(String.valueOf(value));
                }
            }

            @Override
            public AnnotationVisitor visitArray(String name) {
                if ("method".equals(name)) {
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(String item, Object value) {
                            pending.methods.add(String.valueOf(value));
                        }
                    };
                }
                if ("at".equals(name)) {
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String item, String desc) {
                            return atVisitor(pending);
                        }
                    };
                }
                return null;
            }

            @Override
            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                if ("at".equals(name)) {
                    return atVisitor(pending);
                }
                return null;
            }
        };
    }

    /**
     * 读 @At 的 value 与 target
     *
     * M06-011 修复：每个 @At 注解一个 visitor 实例，value/target 就地
     * 收集成对，visitEnd 时追加进 pending.ats——多个 @At 不再互相覆盖
     *
     * @param pending 待定修改
     * @return 注解访问器
     */
    private static AnnotationVisitor atVisitor(Pending pending) {
        return new AnnotationVisitor(Opcodes.ASM9) {
            private String value;
            private String target;

            @Override
            public void visit(String name, Object atValue) {
                if ("value".equals(name)) {
                    value = String.valueOf(atValue);
                } else if ("target".equals(name)) {
                    target = String.valueOf(atValue);
                }
            }

            @Override
            public void visitEnd() {
                pending.ats.add(new String[]{
                        value == null ? "" : value,
                        target == null ? "" : target});
            }
        };
    }

    /**
     * 一条待定修改
     */
    private static final class Pending {

        final String descriptor;
        final String name;
        final String methodDescriptor;
        final List<String> methods = new ArrayList<>();
        /** M06-011：一个 @At 注解一对 [value, target]，多 @At 全部保留 */
        final List<String[]> ats = new ArrayList<>();

        Pending(String descriptor, String name, String methodDescriptor) {
            this.descriptor = descriptor;
            this.name = name;
            this.methodDescriptor = methodDescriptor;
        }

        /**
         * 注解简称
         *
         * @return Inject / Redirect / Overwrite ...
         */
        String kind() {
            int slash = descriptor.lastIndexOf('/');
            return descriptor.substring(slash + 1, descriptor.length() - 1);
        }
    }

    /**
     * 方法体规范化文本
     */
    private static final class CodeCollector extends MethodVisitor {

        private final StringBuilder builder = new StringBuilder();

        CodeCollector() {
            super(Opcodes.ASM9);
        }

        void op(int opcode) {
            builder.append(opcode).append(';');
        }

        CodeCollector text(Object value) {
            builder.append(value);
            return this;
        }

        /**
         * 规范化指令文本的哈希
         *
         * @return SHA-256 十六进制串
         */
        String hash() {
            return sha256(builder.toString());
        }
    }

    /**
     * 计算 SHA-256
     *
     * @param text 文本
     * @return 十六进制串
     */
    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256 实现", e);
        }
    }
}
