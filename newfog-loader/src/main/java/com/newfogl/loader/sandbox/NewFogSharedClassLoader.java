package com.newfogl.loader.sandbox;

import com.newfogl.loader.mixin.MixinEngine;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * NewFogSharedClassLoader - 共享层父加载器
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、3.2 节（类加载器职责）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *   · 加载器（Java 21）只负责规划，把共享层与环境层写进 newfog-rules.json
 *   · 游戏进程（Java 17）启动后由 GameBootstrap 创建本类
 *
 * 职责：
 *   · 持有共享层类路径，由它唯一定义原版类、补丁类、共享接口与 Mixin 运行时
 *   · 集中维护共享白名单，供环境加载器查询，避免前缀散落在多个类里
 *   · 共享类父优先；非共享类只交给父加载器，本加载器不越权定义
 *
 * 不负责：
 *   · 环境隔离（由 NewFogEnvironmentClassLoader 负责）
 *   · 模组扫描与入口调用（由 bootstrap\ModDiscovery 负责）
 *   · 转换管线与审批关卡（下一步接入，届时在 findClass 的读字节与
 *     defineClass 之间插入）
 *
 * 被依赖：
 *   · NewFogEnvironmentClassLoader - 作为三家环境的共同父加载器
 *   · GameBootstrap - 创建唯一实例
 *
 * 类路径来源：
 *   · sharedUrls 来自 newfog-sandbox.json 的 sharedLibs
 *   · SRG 基座模式下由启动器填入 srg jar，原版类就只由本加载器定义
 *   · sharedUrls 为空时退回父加载器，保持旧行为可用
 */
public class NewFogSharedClassLoader extends ClassLoader {

    static {
        registerAsParallelCapable();
    }

    /**
     * 共享白名单：这些前缀下的类只能由共享层定义
     *
     * 依据 11 号文档 3.1 节的初始范围。后续接入审批单后，
     * 这里应从共享层计划读取，不再写死在源码里。
     */
    private static final String[] SHARED_PREFIXES = {
            "net.minecraft.",
            "com.mojang.",
            "org.spongepowered.asm.",
            "com.newfogl.",
            "net.minecraftforge.common.capabilities.",
            "net.minecraftforge.items.",
            "net.minecraftforge.fluids.",
            "net.minecraftforge.energy.",
            "net.neoforged.neoforge.capabilities.",
            "net.neoforged.neoforge.items.",
            "net.neoforged.neoforge.fluids.",
            "net.neoforged.neoforge.energy.",
            "net.fabricmc.fabric.api.transfer.v1.",
            "net.fabricmc.fabric.api.item.v1.",
            "net.fabricmc.fabric.api.lookup.v1.",
            // 兼容层补充：FabricLoader 替身引用 EnvType 与入口接口，
            // 这些类型必须全局唯一，不能让环境从模组 jar 里再定义一份。
            // loader.api 必须一起父优先：房间类路径里的官方 fabric-loader
            // 会提供同名接口，子优先会让模组绑定到未注册容器的官方实现
            "net.fabricmc.api.",
            "net.fabricmc.loader.api."
    };

    /** JDK 前缀：一律交给平台/父加载器，任何一方都不能自己定义 */
    private static final String[] PLATFORM_PREFIXES = {
            "java.",
            "javax.",
            "sun.",
            "jdk.",
            "com.sun."
    };

    private final String sharedName;
    private final URL[] sharedUrls;
    private final List<String> definedClasses;

    /** 运行期审批关卡；为 null 表示本次不启用审批 */
    private final RuntimeApprovalGate approvalGate;

    /** 打开的共享层 jar，按 URL 缓存，避免每读一个类都重新打开 */
    private final java.util.Map<String, java.util.zip.ZipFile> jarCache =
            new java.util.HashMap<>();

    /**
     * @param sharedName 日志名，建议使用 NewFogSharedClassLoader-1
     * @param sharedUrls 共享层类路径；第一阶段允许为空
     * @param parent     父加载器，通常是系统类加载器
     */
    public NewFogSharedClassLoader(String sharedName,
                                   URL[] sharedUrls,
                                   ClassLoader parent) {
        this(sharedName, sharedUrls, parent, null);
    }

    /**
     * 带运行期审批的共享父
     *
     * @param sharedName   日志名
     * @param sharedUrls   共享层类路径
     * @param parent       父加载器
     * @param approvalGate 审批关卡；null 表示不启用
     */
    public NewFogSharedClassLoader(String sharedName,
                                   URL[] sharedUrls,
                                   ClassLoader parent,
                                   RuntimeApprovalGate approvalGate) {
        super(parent);
        this.sharedName = sharedName;
        this.sharedUrls = sharedUrls == null ? new URL[0] : sharedUrls.clone();
        this.definedClasses = Collections.synchronizedList(new ArrayList<>());
        this.approvalGate = approvalGate;
    }

    /**
     * 审批摘要
     *
     * @return 形如 审批通过 123 / 拒绝 0；未启用审批返回空串
     */
    public String approvalSummary() {
        return approvalGate == null ? "" : approvalGate.summary();
    }

    /**
     * 审批拒绝样例
     *
     * @return 最多 20 条；未启用审批返回空列表
     */
    public List<String> approvalRejectSamples() {
        return approvalGate == null ? List.of() : approvalGate.rejectSamples();
    }

    public String getSharedName() {
        return sharedName;
    }

    /**
     * 共享层类路径副本
     *
     * 返回副本，避免调用方改动内部数组。
     */
    public URL[] getSharedUrls() {
        return sharedUrls.clone();
    }

    /**
     * 本加载器定义过的共享类（调试用）
     */
    public List<String> getDefinedClasses() {
        synchronized (definedClasses) {
            return new ArrayList<>(definedClasses);
        }
    }

    /**
     * 判断某个类是否属于共享白名单
     */
    public static boolean isSharedClass(String className) {
        if (className == null) {
            return false;
        }
        for (String prefix : SHARED_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断某个类是否属于 JDK 命名空间
     */
    public static boolean isPlatformClass(String className) {
        if (className == null) {
            return false;
        }
        for (String prefix : PLATFORM_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断某个类是否属于原版命名空间
     *
     * 文档依据：11 号文档 3.1 节（原版类只能由共享层定义）
     *
     * 用途：环境加载器在回退前用它做最后一道判断。模组 jar 里带一份
     * 被改写的原版类时（coremod 做法），第一阶段一律拦截，
     * 等转换审批单接入后再决定放行。
     *
     * @param className 类名
     * @return 属于 net.minecraft / com.mojang 时返回 true
     */
    public static boolean isVanillaClass(String className) {
        if (className == null) {
            return false;
        }
        return className.startsWith("net.minecraft.") || className.startsWith("com.mojang.");
    }

    /**
     * 环境加载器的父优先范围：JDK 类加共享白名单
     */
    public static boolean isParentFirst(String className) {
        return isPlatformClass(className) || isSharedClass(className);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {

        synchronized (getClassLoadingLock(name)) {

            // 1. 已经加载过 → 直接返回
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }

            // 2. 共享类由本加载器定义
            if (isSharedClass(name)) {
                // 第一阶段共享层类路径为空，直接交给父加载器，
                // 避免每加载一个原版类都先抛一次 ClassNotFoundException
                if (sharedUrls.length == 0) {
                    return loadFromParent(name, resolve);
                }

                try {
                    Class<?> c = findClass(name);
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                } catch (ClassNotFoundException e) {
                    // 共享层没有 → 交给父加载器
                    return loadFromParent(name, resolve);
                }
            }

            // 3. 非共享类不越权定义，直接交给父加载器
            return loadFromParent(name, resolve);
        }
    }

    /**
     * 交给父加载器解析
     */
    private Class<?> loadFromParent(String name, boolean resolve)
            throws ClassNotFoundException {
        ClassLoader parent = getParent();
        if (parent == null) {
            parent = ClassLoader.getSystemClassLoader();
        }
        Class<?> c = parent.loadClass(name);
        if (resolve) {
            resolveClass(c);
        }
        return c;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        // 原版类与共享类由本加载器唯一定义（11 号文档 2.2 / 2.4 节）。
        // 非共享类不在这里定义，避免越权。
        if (!isSharedClass(name)) {
            throw new ClassNotFoundException(name + "（不属于共享层）");
        }

        byte[] data = readClassBytes(name.replace('.', '/') + ".class");
        if (data == null) {
            throw new ClassNotFoundException(name + "（共享层类路径里没有）");
        }

        // 原版类必须先过审批：未登记或字节与基线不一致一律拒绝。
        // 强制点就在这里——defineClass 之前（文档 3.6 节）
        if (approvalGate != null && isVanillaClass(name)) {
            RuntimeApprovalGate.Decision decision = approvalGate.check(name, data);
            if (decision != RuntimeApprovalGate.Decision.ALLOW) {
                System.out.println("[NewFog] 审批拒绝 " + name + "（" + decision + "）");
                throw new ClassNotFoundException(name + "（审批拒绝: " + decision + "）");
            }
        }

        definePackageIfNeeded(name);

        // 审批通过后再织入：审批校验的是基线字节，Mixin 不能先于审批。
        // 原版类只在共享父定义一次，这里是"一针一线"真正落点
        String internalName = name.replace('.', '/');
        if (MixinEngine.shouldTransform(internalName)) {
            try {
                data = MixinEngine.transform(internalName, data);
            } catch (Throwable t) {
                // 已通过审批的目标在运行期织入失败，属于我们的接线问题（L4）
                throw new IllegalStateException("共享父 Mixin 失败: " + name, t);
            }
        }

        Class<?> defined = defineClass(name, data, 0, data.length);
        definedClasses.add(name);
        return defined;
    }

    /**
     * 读取共享层里某个类的字节
     *
     * 供 Mixin 的字节来源聚合使用：原版类由共享父提供，
     * 混入类由各房间的环境加载器提供。
     *
     * @param internalName 类内部名
     * @return 字节；没有返回 null
     */
    public byte[] bytesOf(String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return null;
        }
        return readClassBytes(internalName + ".class");
    }

    /**
     * 从共享层类路径读一个 class 的字节
     *
     * @param resourcePath 形如 net/minecraft/client/Main.class
     * @return 字节；找不到返回 null
     */
    private byte[] readClassBytes(String resourcePath) {
        for (URL url : sharedUrls) {
            byte[] data = readFrom(url, resourcePath);
            if (data != null) {
                return data;
            }
        }
        return null;
    }

    /**
     * 从一个 URL 读资源
     *
     * 支持文件系统 jar 与普通目录两种形态；其它协议一律跳过，
     * 避免把网络 URL 引入游戏进程。
     *
     * @param url          共享层条目
     * @param resourcePath 资源路径
     * @return 字节；读不到返回 null
     */
    private byte[] readFrom(URL url, String resourcePath) {
        try {
            String text = url.toString();
            if (text.startsWith("file:") && text.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                String key = text;
                java.util.zip.ZipFile zip = jarCache.get(key);
                if (zip == null) {
                    java.nio.file.Path path = java.nio.file.Path.of(url.toURI());
                    zip = new java.util.zip.ZipFile(path.toFile());
                    jarCache.put(key, zip);
                }
                java.util.zip.ZipEntry entry = zip.getEntry(resourcePath);
                if (entry == null) {
                    return null;
                }
                try (java.io.InputStream in = zip.getInputStream(entry)) {
                    return in.readAllBytes();
                }
            }

            if (text.startsWith("file:")) {
                java.nio.file.Path dir = java.nio.file.Path.of(url.toURI());
                java.nio.file.Path file = dir.resolve(resourcePath);
                return java.nio.file.Files.isRegularFile(file)
                        ? java.nio.file.Files.readAllBytes(file) : null;
            }
            return null;
        } catch (Exception e) {
            // 单个条目读失败按"没有"处理，由调用方继续找下一个 URL
            return null;
        }
    }

    /**
     * 按需定义包
     *
     * @param className 类名
     */
    private void definePackageIfNeeded(String className) {
        int lastDot = className.lastIndexOf('.');
        if (lastDot <= 0) {
            return;
        }
        String packageName = className.substring(0, lastDot);
        if (getDefinedPackage(packageName) != null) {
            return;
        }
        try {
            definePackage(packageName, null, null, null, null, null, null, null);
        } catch (IllegalArgumentException ignored) {
            // 并发下另一线程已定义同名包，忽略
        }
    }

    @Override
    public String toString() {
        return sharedName;
    }
}
