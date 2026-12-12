package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SharedWhitelistResolver - 共享层白名单闭包解析器
 *
 * 文档依据：11 号文档 3.1 节（共享层种子与签名闭包）、3.2 节（类加载器职责）
 *
 * 职责：
 *   · 从原版类、Mixin 运行时、NewFog 类这些种子出发，顺着类签名引用展开，
 *     算出必须由共享父唯一定义的类集合
 *   · 只沿签名走（父类、接口、字段类型、方法参数与返回、泛型签名、注解类型），
 *     不看方法体：方法体引用不影响链接，收进来只会把房间私有类型误提升
 *   · 允许前缀内但材料库找不到的引用记为未解析，交给调用方打日志
 *
 * 不负责：
 *   · 共享层 jar 列表的选取（由 SandboxPlanWriter 归一化）
 *   · 运行期类定义（由 NewFogSharedClassLoader 按白名单执行）
 *
 * 被依赖：
 *   · SandboxPlanWriter - 写计划时算出 sharedWhitelist
 *
 * 说明：
 *   · 索引只记"类名 → jar 路径"，字节按需读取
 *   · 同一个类名在多个 jar 里出现时先到先得，与类加载器顺序一致
 *   · 白名单输出点分名，供 JSON 与名称匹配直接使用
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class SharedWhitelistResolver {

    /** 种子前缀：这些命名空间下的类一开始就属于共享层 */
    private static final String[] SEED_PREFIXES = {
            "net.minecraft.",
            "com.mojang.",
            "com.newfogl.",
            "org.spongepowered.asm."
    };

    /**
     * 允许进入闭包的命名空间
     *
     * 是"可以进来"，不是"整包共享"：只有被共享类签名引用到的类型才真正进来。
     */
    private static final String[] ALLOWED_PREFIXES = {
            "net.minecraft.",
            "com.mojang.",
            "com.newfogl.",
            "org.spongepowered.asm.",
            "net.minecraftforge.",
            "net.neoforged.",
            "cpw.mods.modlauncher.api.",
            "cpw.mods.securejarhandler.",
            "net.fabricmc.fabric.api.transfer.v1.",
            "net.fabricmc.fabric.api.item.v1.",
            "net.fabricmc.fabric.api.lookup.v1."
    };

    /** 描述符与泛型签名里的类名；两种写法都以 L 开头，以 ; 或 < 结束 */
    private static final Pattern CLASS_IN_DESC = Pattern.compile("L([A-Za-z0-9_/$]+)[;<]");

    /** 未解析样例最多保留多少条 */
    private static final int MAX_UNRESOLVED_SAMPLES = 40;

    private SharedWhitelistResolver() {
    }

    /**
     * 闭包结果
     */
    public static final class Result {

        /** 必须由共享父定义的类（点分名，已排序） */
        public final Set<String> classes;
        /** 未解析引用样例（点分名） */
        public final Set<String> unresolvedSamples;
        /** 未解析引用总数 */
        public final int unresolvedCount;
        /** 实际扫描过的类数 */
        public final int scanned;

        Result(Set<String> classes, Set<String> unresolvedSamples,
               int unresolvedCount, int scanned) {
            this.classes = classes;
            this.unresolvedSamples = unresolvedSamples;
            this.unresolvedCount = unresolvedCount;
            this.scanned = scanned;
        }

        /**
         * 白名单是否为空
         *
         * @return 没有可共享类时返回 true
         */
        public boolean isEmpty() {
            return classes.isEmpty();
        }
    }

    /**
     * 计算共享层白名单闭包
     *
     * @param jars   共享层材料库（顺序即类查找顺序）
     * @param logger 日志
     * @return 闭包结果；材料库为空时返回空结果
     */
    public static Result resolve(List<Path> jars, NewFogLogger logger) {
        Map<String, Path> index = new HashMap<>();
        List<Path> ordered = new ArrayList<>();
        if (jars != null) {
            for (Path jar : jars) {
                if (jar == null) {
                    continue;
                }
                ordered.add(jar);
                indexJar(jar, index, logger);
            }
        }
        if (index.isEmpty()) {
            return new Result(new TreeSet<>(), new TreeSet<>(), 0, 0);
        }

        Set<String> accepted = new LinkedHashSet<>();
        Set<String> unresolved = new LinkedHashSet<>();
        int unresolvedCount = 0;

        Deque<String> queue = new ArrayDeque<>();
        for (String internal : index.keySet()) {
            if (matchesAny(dotted(internal), SEED_PREFIXES) && accepted.add(internal)) {
                queue.add(internal);
            }
        }

        Map<Path, ZipFile> openJars = new HashMap<>();
        int scanned = 0;
        try {
            while (!queue.isEmpty()) {
                String internal = queue.poll();
                Path jar = index.get(internal);
                byte[] bytes = readClass(jar, internal, openJars);
                if (bytes == null) {
                    continue;
                }
                scanned++;
                for (String ref : references(bytes)) {
                    String dottedRef = dotted(ref);
                    if (!matchesAny(dottedRef, ALLOWED_PREFIXES)) {
                        continue;
                    }
                    if (accepted.contains(ref)) {
                        continue;
                    }
                    if (!index.containsKey(ref)) {
                        // com.mojang / NewFog / Mixin 运行时由系统类路径提供，
                        // 不在材料库里不算缺口；只有加载器相关命名空间缺了才要报警
                        if (isGapNamespace(dottedRef)) {
                            unresolvedCount++;
                            if (unresolved.size() < MAX_UNRESOLVED_SAMPLES) {
                                unresolved.add(dottedRef);
                            }
                        }
                        continue;
                    }
                    accepted.add(ref);
                    queue.add(ref);
                }
            }
        } finally {
            for (ZipFile zip : openJars.values()) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                    // 关闭失败不影响结果
                }
            }
        }

        Set<String> classes = new TreeSet<>();
        for (String internal : accepted) {
            classes.add(dotted(internal));
        }

        // 加载器命名空间整包进共享层：Java 的包级访问不允许同包类分属两个
        // 加载器，只按签名收类会把 GameData / RegistryBuilder 这种同包互访拆开，
        // 运行期直接 IllegalAccessError。整包进共享层也是官方语义：一个 JVM
        // 只有一份 Forge 运行时
        for (String internal : index.keySet()) {
            String name = dotted(internal);
            if (isLoaderNamespace(name)) {
                classes.add(name);
            }
        }

        if (logger != null) {
            logger.info(LogModule.Launcher, "共享层闭包: 材料库 " + ordered.size()
                    + " 个 jar，扫描 " + scanned + " 个类，白名单 " + classes.size()
                    + " 个类，未解析引用 " + unresolvedCount + " 处");
            for (String sample : unresolved) {
                logger.info(LogModule.Launcher, "共享层缺口: " + sample);
            }
        }
        return new Result(classes, unresolved, unresolvedCount, scanned);
    }

    /**
     * 给一个 jar 建"类名 → jar"索引
     *
     * @param jar    jar 路径
     * @param index  索引，先到先得
     * @param logger 日志，可为空
     */
    private static void indexJar(Path jar, Map<String, Path> index, NewFogLogger logger) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/")) {
                    continue;
                }
                index.putIfAbsent(name.substring(0, name.length() - ".class".length()), jar);
            }
        } catch (IOException e) {
            if (logger != null) {
                logger.error(LogModule.Launcher, "共享层 jar 读取失败: "
                        + jar.getFileName() + "，" + e.getMessage());
            }
        }
    }

    /**
     * 读一个类的字节
     *
     * @param jar      所在 jar
     * @param internal 内部名
     * @param openJars 已打开的 jar 缓存
     * @return 字节；读不到返回 null
     */
    private static byte[] readClass(Path jar, String internal, Map<Path, ZipFile> openJars) {
        if (jar == null) {
            return null;
        }
        try {
            ZipFile zip = openJars.get(jar);
            if (zip == null) {
                zip = new ZipFile(jar.toFile());
                openJars.put(jar, zip);
            }
            ZipEntry entry = zip.getEntry(internal + ".class");
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 收集一个类在签名上引用到的类
     *
     * @param bytes 类字节
     * @return 被引用的内部名集合
     */
    private static Set<String> references(byte[] bytes) {
        Set<String> refs = new HashSet<>();
        try {
            ClassReader reader = new ClassReader(bytes);
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, String signature,
                                  String superName, String[] interfaces) {
                    if (superName != null) {
                        refs.add(superName);
                    }
                    if (interfaces != null) {
                        for (String itf : interfaces) {
                            if (itf != null) {
                                refs.add(itf);
                            }
                        }
                    }
                    addSignature(signature, refs);
                }

                @Override
                public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    addDescriptor(descriptor, refs);
                    return null;
                }

                @Override
                public FieldVisitor visitField(int access, String name, String descriptor,
                                               String signature, Object value) {
                    addDescriptor(descriptor, refs);
                    addSignature(signature, refs);
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                 String signature, String[] exceptions) {
                    addDescriptor(descriptor, refs);
                    addSignature(signature, refs);
                    if (exceptions != null) {
                        for (String ex : exceptions) {
                            if (ex != null) {
                                refs.add(ex);
                            }
                        }
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            // 读不懂的字节不参与闭包，交给运行期按缺口暴露
            return refs;
        }
        return refs;
    }

    /**
     * 从描述符里提取类名
     *
     * @param descriptor 字段或方法描述符
     * @param refs       输出集合
     */
    private static void addDescriptor(String descriptor, Set<String> refs) {
        if (descriptor == null || descriptor.isEmpty()) {
            return;
        }
        Matcher matcher = CLASS_IN_DESC.matcher(descriptor);
        while (matcher.find()) {
            refs.add(matcher.group(1));
        }
    }

    /**
     * 从泛型签名里提取类名
     *
     * @param signature 泛型签名，可为空
     * @param refs      输出集合
     */
    private static void addSignature(String signature, Set<String> refs) {
        if (signature == null || signature.isEmpty()) {
            return;
        }
        Matcher matcher = CLASS_IN_DESC.matcher(signature);
        while (matcher.find()) {
            refs.add(matcher.group(1));
        }
    }

    /**
     * 是否加载器命名空间
     *
     * 这些命名空间必须整包同层，不能按类拆分
     *
     * @param className 点分名
     * @return 属于加载器命名空间返回 true
     */
    private static boolean isLoaderNamespace(String className) {
        return className.startsWith("net.minecraftforge.")
                || className.startsWith("net.neoforged.")
                || className.startsWith("cpw.mods.");
    }

    /**
     * 缺失时是否值得报警的命名空间
     *
     * @param className 点分名
     * @return 加载器相关命名空间返回 true
     */
    private static boolean isGapNamespace(String className) {
        return className.startsWith("net.minecraftforge.")
                || className.startsWith("net.neoforged.")
                || className.startsWith("cpw.mods.")
                || className.startsWith("net.fabricmc.");
    }

    /**
     * 内部名转点分名
     *
     * @param internal 内部名
     * @return 点分名
     */
    private static String dotted(String internal) {
        return internal.replace('/', '.');
    }

    /**
     * 是否命中任意前缀
     *
     * @param className 点分名
     * @param prefixes  前缀表
     * @return 命中返回 true
     */
    private static boolean matchesAny(String className, String[] prefixes) {
        if (className == null) {
            return false;
        }
        for (String prefix : prefixes) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
