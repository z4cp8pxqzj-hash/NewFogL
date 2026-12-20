package com.newfogl.loader.mixin;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * MixinEngineSelfTest - Mixin 引擎的离线自检
 *
 * 文档依据：11 号文档 5.1 节交付 6（TransformTrial 支持 Mixin 试用）
 *
 * 职责：
 *   · 用 ASM 现场生成"目标类 + 混入类 + 配置"，不依赖任何真实模组
 *   · 验证正确注入：目标方法被改写，调用返回注入值
 *   · 验证错误注入点：目标方法不存在时必须失败，不能静默放过
 *
 * 不负责：
 *   · 真实模组与 refmap（下一步接入）
 *   · 类加载器集成（由环境加载器在 defineClass 前调用）
 *
 * 依赖：
 *   · MixinEngine - 初始化、登记配置、转换
 *   · ASM - 现场生成目标类与混入类
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp "newfog-loader\build\classes;newfog-loader\lib\*" \
 *        com.newfogl.loader.mixin.MixinEngineSelfTest
 *
 * 说明：
 *   · 退出码 0 表示全部断言通过
 *   · 临时文件写在系统临时目录，跑完删除
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinEngineSelfTest {

    private static final int CLASS_VERSION = Opcodes.V17;
    private static final String TARGET = "nf/target/Widget";
    private static final String BAD_TARGET = "nf/target/Widget2";

    private static int passed;
    private static int failed;

    private MixinEngineSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("newfog-mixin-");
        try {
            Map<String, byte[]> classes = new LinkedHashMap<>();
            classes.put(TARGET, createTargetClass(TARGET, 1));
            classes.put(BAD_TARGET, createTargetClass(BAD_TARGET, 7));
            classes.put("nf/mixin/WidgetMixin", createMixinClass("nf/mixin/WidgetMixin", TARGET, "value"));
            classes.put("nf/mixin/Widget2Mixin",
                    createMixinClass("nf/mixin/Widget2Mixin", BAD_TARGET, "missing"));

            writeClass(dir, "nf/mixin/WidgetMixin.class", classes.get("nf/mixin/WidgetMixin"));
            writeClass(dir, "nf/mixin/Widget2Mixin.class", classes.get("nf/mixin/Widget2Mixin"));
            writeText(dir.resolve("nf.mixins.json"), createConfig("WidgetMixin"));
            writeText(dir.resolve("nf-bad.mixins.json"), createConfig("Widget2Mixin"));

            TestLoader mixinLoader = new TestLoader(dir.toUri().toURL(), classes);

            // 审批名单必须显式给出：NewFogMixinErrorHandler 的逐条裁决依赖
            // MixinEngine.isApprovedTarget，名单为空时一切失败都按"被拒步骤跳过"
            // 处理，坏用例就测不到"通过目标出错必须让加载失败"这条契约
            MixinEngine.initialize(mixinLoader, classes::get,
                    java.util.Set.of(TARGET, BAD_TARGET));
            System.out.println("[就绪] " + MixinEngine.isReady()
                    + "，服务 " + org.spongepowered.asm.service.MixinService.getService().getName()
                    + "，兼容级别 " + org.spongepowered.asm.mixin.MixinEnvironment
                    .getCompatibilityLevel());

            // 两份配置在第一次转换前一起登记：Mixin 的选择状态按阶段缓存，
            // 转换之后再补登记可能不会被选中
            MixinEngine.addConfiguration("nf.mixins.json");
            MixinEngine.addConfiguration("nf-bad.mixins.json");

            System.out.println("[配置] 已登记 " + MixinEngine.configurations()
                    + "，解析成功 " + org.spongepowered.asm.mixin.Mixins.getConfigs().size() + " 份");
            try {
                Class<?> handler = org.spongepowered.asm.service.MixinService.getService()
                        .getClassProvider().findClass(
                                NewFogMixinErrorHandler.class.getName(), true);
                System.out.println("[处理器] 服务可实例化: " + (handler != null));
            } catch (Throwable t) {
                System.out.println("[处理器] 服务加载失败: " + t);
            }
            System.out.println("[匹配] couldTransform(" + TARGET + ") = "
                    + MixinEngine.couldTransform(TARGET)
                    + "，当前环境 "
                    + org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().getPhase()
                    + "，已选混入类 "
                    + org.spongepowered.asm.mixin.Mixins.getMixinsForClass(TARGET).size());

            // 1. 正确注入
            byte[] original = classes.get(TARGET);
            byte[] transformed = MixinEngine.transform(TARGET, original);
            check("目标类字节被改写", transformed != null
                    && !java.util.Arrays.equals(original, transformed));
            Object value = invokeValue(transformed);
            check("注入生效（返回 42，原值 1）", Integer.valueOf(42).equals(value));
            System.out.println("        注入后 value() = " + value);

            // 2. 错误注入点：NewFog 的规则是"要么整条生效，要么拒绝"。
            //    Mixin 默认会静默跳过找不到目标的注入，这里必须抛错，
            //    不能把合并了一半的类交给 defineClass
            // M06-016 顺带核对：断言口径修正。审批通过的 mixin 在准备/应用阶段
            // 失败时错误处理器返回 ERROR，Mixin 重抛的是它自己的注入异常
            // InvalidMixinException -> MixinTransformerError，实测与 javap 核对），
            // 已用 javap 核对），不是 MixinError。契约是"整条拒绝 + 不返回字节"，
            // 异常类型属于 Mixin 的分类，不能钉死成 MixinError
            System.out.println("[坏用例] couldTransform(" + BAD_TARGET + ") = "
                    + MixinEngine.couldTransform(BAD_TARGET));
            Throwable failure = null;
            byte[] badResult = null;
            try {
                badResult = MixinEngine.transform(BAD_TARGET, classes.get(BAD_TARGET));
            } catch (Throwable t) {
                failure = t;
            }
            check("错误注入点被拒绝（抛 Mixin 子系统异常）", failure != null
                    && badResult == null
                    && (failure instanceof org.spongepowered.asm.mixin.throwables.MixinException
                            || failure instanceof org.spongepowered.asm.mixin.throwables.MixinError));
            System.out.println("        坏用例: 异常=" + (failure == null
                    ? "无" : failure.getClass().getSimpleName())
                    + "，字节=" + (badResult == null ? "未返回" : "返回了"));
        } finally {
            deleteTree(dir);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 定义被改写的类并调用 value()
     *
     * @param bytes 改写的目标类字节
     * @return 返回值
     * @throws Exception 反射失败
     */
    private static Object invokeValue(byte[] bytes) throws Exception {
        return invokeValueOf(bytes, TARGET);
    }

    /**
     * 定义指定类的字节并调用 value()
     *
     * @param bytes        类字节
     * @param internalName 类内部名
     * @return 返回值
     * @throws Exception 反射失败
     */
    private static Object invokeValueOf(byte[] bytes, String internalName) throws Exception {
        Class<?> clazz = new TargetLoader(bytes, internalName).define();
        Object instance = clazz.getDeclaredConstructor().newInstance();
        Method method = clazz.getMethod("value");
        return method.invoke(instance);
    }

    /**
     * 只用来定义被改写的目标类，其余类交给父加载器
     */
    private static final class TargetLoader extends ClassLoader {

        private final byte[] bytes;
        private final String internalName;

        TargetLoader(byte[] bytes, String internalName) {
            super(MixinEngineSelfTest.class.getClassLoader());
            this.bytes = bytes;
            this.internalName = internalName;
        }

        Class<?> define() {
            return defineClass(internalName.replace('/', '.'), bytes, 0, bytes.length);
        }
    }

    /**
     * 测试用加载器：资源从临时目录读，类从内存字节定义
     *
     * Mixin 解析 @Mixin(目标.class) 时可能真的去加载目标类，
     * 所以这里必须能定义"目标类"和"混入类"，不能只放资源。
     */
    private static final class TestLoader extends URLClassLoader {

        private final Map<String, byte[]> classes;

        TestLoader(URL url, Map<String, byte[]> classes) {
            super(new URL[]{url}, MixinEngineSelfTest.class.getClassLoader());
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name.replace('.', '/'));
            if (bytes == null) {
                return super.findClass(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /**
     * 生成目标类：public int value() { return n; }
     *
     * @param internalName 类内部名
     * @param value        返回值
     * @return 类字节
     */
    private static byte[] createTargetClass(String internalName, int value) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                internalName, null, "java/lang/Object", null);

        MethodVisitor init = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V",
                null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
                "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();

        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, "value", "()I",
                null, null);
        method.visitCode();
        method.visitIntInsn(Opcodes.BIPUSH, value);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 生成混入类：@Mixin(目标) + @Inject(method=..., at=RETURN, cancellable)
     *
     * @param internalName 混入类内部名
     * @param target       目标类内部名
     * @param methodName   要注入的方法名
     * @return 类字节
     */
    private static byte[] createMixinClass(String internalName, String target, String methodName) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                internalName, null, "java/lang/Object", null);

        AnnotationVisitor mixin = writer.visitAnnotation(
                "Lorg/spongepowered/asm/mixin/Mixin;", false);
        // 用类字面量形式：Mixin 会登记成内部名（nf/target/Widget），
        // targets="nf.target.Widget" 会按点分名登记，和 transform 时的内部名对不上
        AnnotationVisitor values = mixin.visitArray("value");
        values.visit(null, Type.getObjectType(target));
        values.visitEnd();
        mixin.visitEnd();

        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PRIVATE, "onValue",
                "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
                null, null);
        // @Inject 是 RUNTIME 保留 → 必须写进 RuntimeVisibleAnnotations；
        // @Mixin 是 CLASS 保留 → 写进 RuntimeInvisibleAnnotations
        AnnotationVisitor inject = method.visitAnnotation(
                "Lorg/spongepowered/asm/mixin/injection/Inject;", true);
        inject.visit("method", methodName);
        AnnotationVisitor at = inject.visitAnnotation("at",
                "Lorg/spongepowered/asm/mixin/injection/At;");
        at.visit("value", "RETURN");
        at.visitEnd();
        inject.visit("cancellable", true);
        inject.visitEnd();

        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitIntInsn(Opcodes.BIPUSH, 42);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf",
                "(I)Ljava/lang/Integer;", false);
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
                "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable",
                "setReturnValue", "(Ljava/lang/Object;)V", false);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(2, 2);
        method.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 生成 mixin 配置
     *
     * @param mixinClassName 混入类简单名
     * @return 配置文本
     */
    private static String createConfig(String mixinClassName) {
        return "{\n"
                + "  \"required\": true,\n"
                + "  \"package\": \"nf.mixin\",\n"
                + "  \"compatibilityLevel\": \"JAVA_17\",\n"
                + "  \"mixins\": [\"" + mixinClassName + "\"]\n"
                + "}\n";
    }

    /**
     * 写类文件
     *
     * @param dir      根目录
     * @param name     相对路径
     * @param bytes    字节
     * @throws IOException 写入失败
     */
    private static void writeClass(Path dir, String name, byte[] bytes) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    /**
     * 写文本文件
     *
     * @param file 文件
     * @param text 文本
     * @throws IOException 写入失败
     */
    private static void writeText(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响结论
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }
}
