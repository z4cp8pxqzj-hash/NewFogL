package com.newfogl.loader.sandbox;

import com.newfogl.loader.approval.NamespaceMapper;
import com.newfogl.loader.approval.PreTransformer;
import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;
import net.fabricmc.api.ModInitializer;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * FabricSimplePathSelfTest - Fabric 简单路线（无 Mixin）的离线端到端自检
 *
 * 文档依据：11 号文档 3.5 节（预转换）、3.8 节（命名空间统一）、
 *           03 号文档 10.2 节（共享父与环境加载器）
 *
 * 职责：
 *   · 现场造一个 Fabric 模组：实现 ModInitializer，并引用 intermediary 类名
 *   · 用真实映射链预转换成 SRG，再交给共享父 + 环境加载器加载
 *   · 验证：原版类由共享父定义、模组类可加载、入口接口可用、内嵌资源可见
 *
 * 不负责：
 *   · Mixin 注入（属于复杂路线，由 MixinEngineSelfTest 覆盖）
 *   · 真正启动游戏
 *
 * 依赖：
 *   · IntermediaryToOfficialMappings / PreTransformer - intermediary → SRG
 *   · NewFogSharedClassLoader / NewFogEnvironmentClassLoader - 类加载
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp "newfog-loader\build\classes" \
 *        com.newfogl.loader.sandbox.FabricSimplePathSelfTest \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;srg jar&gt;
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricSimplePathSelfTest {

    private static final int CLASS_VERSION = Opcodes.V17;
    private static final String PROBE = "nf/probe/ProbeMod";
    private static final String USES_VANILLA = "nf/probe/UsesVanilla";
    private static final String NESTED_MARKER = "nf/probe/nested/Marker";

    private static int passed;
    private static int failed;

    private FabricSimplePathSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("用法: FabricSimplePathSelfTest "
                    + "<intermediary jar> <libraries 目录> <srg jar>");
            System.exit(1);
        }
        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);

        Path temp = Files.createTempDirectory("newfog-fabric-");
        try {
            IntermediaryToOfficialMappings chain =
                    IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
            String expected = chain.mapClass("net/minecraft/class_1297");
            check("映射链能定位 class_1297 → " + expected,
                    expected != null && !expected.isEmpty());

            Path source = temp.resolve("probe.jar");
            writeProbeJar(source);
            Path output = temp.resolve("probe-transformed.jar");
            PreTransformer.transformJar(source, output,
                    new NewFogClassRemapper(chain),
                    new NamespaceMapper(chain, null));

            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "NewFogSharedClassLoader-Probe", new java.net.URL[]{srgJar.toUri().toURL()},
                    FabricSimplePathSelfTest.class.getClassLoader(), null);
            NewFogEnvironmentClassLoader env = new NewFogEnvironmentClassLoader(
                    "NewFogSandboxClassLoader-Fabric-Probe",
                    new java.net.URL[]{output.toUri().toURL()}, shared, null);

            Class<?> usesVanilla = env.loadClass("nf.probe.UsesVanilla");
            Object type = usesVanilla.getMethod("type").invoke(
                    usesVanilla.getDeclaredConstructor().newInstance());
            check("模组类里的原版引用已翻成官方名",
                    type instanceof Class && expected.replace('/', '.')
                            .equals(((Class<?>) type).getName()));
            check("原版类由共享父定义",
                    type instanceof Class && ((Class<?>) type).getClassLoader() == shared);

            Class<?> mod = env.loadClass(PROBE.replace('/', '.'));
            check("模组入口实现 ModInitializer 且能实例化",
                    ModInitializer.class.isAssignableFrom(mod)
                            && mod.getDeclaredConstructor().newInstance() != null);

            Class<?> marker = env.loadClass(NESTED_MARKER.replace('/', '.'));
            check("内嵌 jar 的类可见", marker != null);
            try (InputStream in = env.getResourceAsStream("nfprobe.txt")) {
                check("内嵌 jar 的资源可见", in != null
                        && new String(in.readAllBytes(), StandardCharsets.UTF_8)
                        .contains("nested"));
            }
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 写测试模组 jar
     *
     * @param jar 目标文件
     * @throws IOException 写入失败
     */
    private static void writeProbeJar(Path jar) throws IOException {
        byte[] nested = nestedJar();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            entry(out, "fabric.mod.json", "{\"id\":\"nfprobe\",\"version\":\"1.0.0\","
                    + "\"entrypoints\":{\"main\":[\"nf.probe.ProbeMod\"]}}");
            entry(out, PROBE + ".class", probeMod());
            entry(out, USES_VANILLA + ".class", usesVanilla());
            out.putNextEntry(new ZipEntry("META-INF/jars/extra.jar"));
            out.write(nested);
            out.closeEntry();
        }
    }

    /**
     * 内嵌 jar：一个空类 + 一个资源
     *
     * @return jar 字节
     * @throws IOException 写入失败
     */
    private static byte[] nestedJar() throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buffer)) {
            entry(out, NESTED_MARKER + ".class", emptyClass(NESTED_MARKER));
            entry(out, "nfprobe.txt", "nested");
        }
        return buffer.toByteArray();
    }

    /**
     * 生成实现 ModInitializer 的模组入口
     *
     * @return 类字节
     */
    private static byte[] probeMod() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                PROBE, null, "java/lang/Object",
                new String[]{"net/fabricmc/api/ModInitializer"});
        constructor(writer);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC,
                "onInitialize", "()V", null, null);
        method.visitCode();
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 1);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 生成引用 intermediary 原版类的模组类
     *
     * @return 类字节
     */
    private static byte[] usesVanilla() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                USES_VANILLA, null, "java/lang/Object", null);
        constructor(writer);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC,
                "type", "()Ljava/lang/Class;", null, null);
        method.visitCode();
        method.visitLdcInsn(Type.getObjectType("net/minecraft/class_1297"));
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 生成空类
     *
     * @param name 内部名
     * @return 类字节
     */
    private static byte[] emptyClass(String name) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                name, null, "java/lang/Object", null);
        constructor(writer);
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 追加默认构造器
     *
     * @param writer 类写入器
     */
    private static void constructor(ClassWriter writer) {
        MethodVisitor init = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V",
                null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
                "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
    }

    /**
     * 写一个文本条目
     *
     * @param out     输出流
     * @param name    条目名
     * @param content 文本或字节
     * @throws IOException 写入失败
     */
    private static void entry(ZipOutputStream out, String name, String content)
            throws IOException {
        entry(out, name, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 写一个字节条目
     *
     * @param out  输出流
     * @param name 条目名
     * @param data 字节
     * @throws IOException 写入失败
     */
    private static void entry(ZipOutputStream out, String name, byte[] data)
            throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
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

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (java.util.stream.Stream<Path> stream = Files.walk(dir)) {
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
}
