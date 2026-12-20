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
            // net.fabricmc.api / net.fabricmc.loader.api 不再父优先：
            // Fabric 房间跑的是官方 fabric-loader，这两个包必须由房间自己提供，
            // 父优先会让官方实现与模组各自绑定到两份同名接口（官方版 + 转接版）
            // 非 Fabric 房间仍按父优先解析，行为不变（见房间加载器的 fabricNamespaceLocal）
            // 第三方公共库：Mixin 插件与模组都会碰，必须全局唯一，
            // 否则与 app 加载器各有一份会在链接时触发 loader constraint violation
            "org.objectweb.asm.",
            "org.slf4j.",
            "org.apache.logging.log4j.",
            "com.google.gson.",
            "com.google.common.",
            "it.unimi.dsi.fastutil."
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

    /** 计划算出的精确白名单（点分名）；为空表示只按静态前缀判断 */
    private final java.util.Set<String> whitelist;

    /** 运行期审批关卡；为 null 表示本次不启用审批 */
    private final RuntimeApprovalGate approvalGate;

    /**
     * 打开的共享层 jar，按 URL 缓存，避免每读一个类都重新打开
     *
     * M05-001 修复：registerAsParallelCapable 已开启，多线程会并发
     * 走 readFrom；HashMap 并发 put 会丢条目甚至损坏表结构，改用
     * ConcurrentHashMap
     */
    private final java.util.Map<String, java.util.zip.ZipFile> jarCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * @param sharedName 日志名，建议使用 NewFogSharedClassLoader-1
     * @param sharedUrls 共享层类路径；第一阶段允许为空
     * @param parent     父加载器，通常是系统类加载器
     */
    public NewFogSharedClassLoader(String sharedName,
                                   URL[] sharedUrls,
                                   ClassLoader parent) {
        this(sharedName, sharedUrls, parent, null, null);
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
        this(sharedName, sharedUrls, parent, approvalGate, null);
    }

    /**
     * 带审批与精确白名单的共享父
     *
     * 文档依据：11 号文档 3.1 节（白名单按签名闭包展开）
     *
     * @param sharedName   日志名
     * @param sharedUrls   共享层类路径
     * @param parent       父加载器
     * @param approvalGate 审批关卡；null 表示不启用
     * @param whitelist    计划算出的精确类名（点分）；null 表示只按静态前缀
     */
    public NewFogSharedClassLoader(String sharedName,
                                   URL[] sharedUrls,
                                   ClassLoader parent,
                                   RuntimeApprovalGate approvalGate,
                                   java.util.Set<String> whitelist) {
        super(parent);
        this.sharedName = sharedName;
        this.sharedUrls = sharedUrls == null ? new URL[0] : sharedUrls.clone();
        this.definedClasses = Collections.synchronizedList(new ArrayList<>());
        this.approvalGate = approvalGate;
        this.whitelist = whitelist == null
                ? java.util.Set.of() : java.util.Set.copyOf(whitelist);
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

    /**
     * 无基线放行样例（M05-005，11 号文档 3.2 / 3.6 节）
     *
     * @return 最多 20 条；未启用审批返回空列表
     */
    public List<String> approvalExemptSamples() {
        return approvalGate == null ? List.of() : approvalGate.exemptSamples();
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
     * 本实例是否把某个类当作共享类
     *
     * 文档依据：11 号文档 3.1 节（白名单按签名闭包展开）
     *
     * 说明：
     *   · 静态前缀是种子，精确白名单是闭包结果，两者取并集
     *   · 房间加载器也通过这个方法判断"该不该父优先"
     *
     * @param className 点分名
     * @return 属于共享层返回 true
     */
    public boolean isShared(String className) {
        return isSharedClass(className)
                || (className != null && whitelist.contains(className));
    }

    /**
     * 某个包是否已由共享层定义
     *
     * M05-007 修复：环境加载器定义类前用它做同包跨层检测——同一包名
     * 的类同时落在共享层与环境层时，跨加载器访问包私有成员会
     * IllegalAccessError。规划侧已按签名闭包处理，这里给运行期提供
     * "谁在跨层"的可见性（观测，不拒绝）
     *
     * @param packageName 点分包名
     * @return 共享层已定义该包返回 true
     */
    public boolean isPackageDefined(String packageName) {
        return packageName != null && getDefinedPackage(packageName) != null;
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
     * 兼容层命名空间：非 Fabric 房间仍然父优先解析，取系统类路径上的转接实现
     *
     * Fabric 房间例外：它跑官方 fabric-loader，这两个包必须由房间自己提供。
     */
    private static final String[] LEGACY_FABRIC_API_PREFIXES = {
            "net.fabricmc.api.",
            "net.fabricmc.loader.api."
    };

    /** Fabric 命名空间的公共前缀 */
    private static final String FABRIC_NAMESPACE = "net.fabricmc.";

    /** 非 Fabric 房间是否父优先解析 Fabric 接口 */
    public static boolean isLegacyFabricInterface(String className) {
        if (className == null) {
            return false;
        }
        for (String prefix : LEGACY_FABRIC_API_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否 Fabric 命名空间
     *
     * @param className 类名
     * @return net.fabricmc.* 返回 true
     */
    public static boolean isFabricNamespace(String className) {
        return className != null && className.startsWith(FABRIC_NAMESPACE);
    }

    /**
     * 环境加载器的父优先范围：JDK 类加共享白名单
     */
    public static boolean isParentFirst(String className) {
        return isPlatformClass(className) || isSharedClass(className);
    }

    /** 房间加载器；共享父解析不到非原版类时按顺序问它们 */
    private volatile java.util.List<ClassLoader> roomFallbacks = java.util.List.of();

    /** Fabric 房间加载器；net.fabricmc.* 优先由它解析（官方 fabric-loader 在那里） */
    private volatile ClassLoader fabricRoom;

    /** Forge 变换件管线句柄；仅 Forge 房间激活时注入，Fabric 房间保持 null。
     *  管线类由 BOOT 侧子加载器定义（官方类型只在 BOOT 层可见），这里只持
     *  Object 句柄，调用点用反射（11 号文档 3.11 节） */
    private volatile Object forgePipeline;

    /**
     * 登记 Forge 变换件管线
     *
     * 文档依据：11 号文档 5.1.1 节（交付顺序第 2 项）
     *
     * 用途：共享父定义原版类时，在审批通过之后、Mixin 织入之前，
     * 跑一遍官方变换件（AT→DistCleaner→coremod→launch plugin）。
     * 只有 Forge 房间存在时由 GameBootstrap 注入；Fabric 房间不设。
     *
     * @param pipeline Forge 变换件管线；null 表示不启用
     */
    public void setForgePipeline(Object pipeline) {
        this.forgePipeline = pipeline;
    }

    /**
     * 登记 Fabric 房间加载器
     *
     * 用途：原版类由共享父定义，但混入进原版的代码会引用 net.fabricmc.*；
     * 这些类型只能来自官方 fabric-loader，必须由 Fabric 房间回答，
     * 否则同一份接口会出现两个定义
     *
     * @param room Fabric 房间加载器；可为空
     */
    public void setFabricRoom(ClassLoader room) {
        this.fabricRoom = room;
    }

    /** 是否已在"共享父 → 房间"的回退链里，防止房间再回调形成死循环 */
    private static final ThreadLocal<Boolean> IN_FALLBACK =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 登记房间加载器作为非原版类的回退来源
     *
     * 文档依据：11 号文档 2.2 节（原版类唯一）、3.1 节（房间提供混入类）
     *
     * 用途：Mixin 把访问器注进原版类后，定义原版类时要能解析到房间里的
     * 访问器接口，否则会 NoClassDefFoundError。
     *
     * @param rooms 房间加载器，按优先顺序
     */
    public void setRoomFallbacks(java.util.List<ClassLoader> rooms) {
        this.roomFallbacks = rooms == null ? java.util.List.of() : java.util.List.copyOf(rooms);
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

            // 2. Fabric 命名空间优先问 Fabric 房间：官方 fabric-loader 在那里，
            // 共享父自己不能定义，也不能让系统类路径上的转接实现抢在前面
            if (isFabricNamespace(name) && !IN_FALLBACK.get()) {
                ClassLoader room = fabricRoom;
                if (room != null) {
                    IN_FALLBACK.set(Boolean.TRUE);
                    try {
                        return room.loadClass(name);
                    } catch (ClassNotFoundException ignored) {
                        // 房间没有（例如没装对应 Fabric API 模块），继续常规路径
                    } finally {
                        IN_FALLBACK.set(Boolean.FALSE);
                    }
                }
            }

            // 3. 共享类由本加载器定义
            if (isShared(name)) {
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

            // 3. 非共享类不越权定义：先交给父加载器，父链也没有时
            // 再问房间（Mixin 注入到原版类里的访问器/辅助类住在房间里，
            // 定义原版类时需要解析到它们，否则 NoClassDefFoundError）。
            // 房间自己加载失败时会再回到本加载器，这里用线程标记切断回环
            try {
                return loadFromParent(name, resolve);
            } catch (ClassNotFoundException e) {
                if (isVanillaClass(name) || IN_FALLBACK.get()) {
                    throw e;
                }
                IN_FALLBACK.set(Boolean.TRUE);
                try {
                    for (ClassLoader room : roomFallbacks) {
                        try {
                            return room.loadClass(name);
                        } catch (ClassNotFoundException ignored) {
                            // 换下一个房间
                        }
                    }
                    throw e;
                } finally {
                    IN_FALLBACK.set(Boolean.FALSE);
                }
            }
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
        if (!isShared(name)) {
            throw new ClassNotFoundException(name + "（不属于共享层）");
        }

        byte[] data = readClassBytes(name.replace('.', '/') + ".class");
        if (data == null) {
            throw new ClassNotFoundException(name + "（共享层类路径里没有）");
        }

        // 原版类必须先过审批：未登记或字节与基线不一致一律拒绝。
        // 强制点就在这里——defineClass 之前（文档 3.6 节）
        // M05-005：第三方共享库同样过这道门，只是"未登记"改判成
        // EXEMPT_NO_BASELINE（无基线可核对，显式放行并计数），
        // 不再是"干脆不问"
        if (approvalGate != null) {
            RuntimeApprovalGate.Decision decision =
                    approvalGate.check(name, data, isVanillaClass(name));
            if (decision != RuntimeApprovalGate.Decision.ALLOW
                    && decision != RuntimeApprovalGate.Decision.EXEMPT_NO_BASELINE) {
                System.out.println("[NewFog] 审批拒绝 " + name + "（" + decision + "）");
                throw new ClassNotFoundException(name + "（审批拒绝: " + decision + "）");
            }
        }

        definePackageIfNeeded(name);

        // 审批通过后、Mixin 织入前跑官方 Forge 变换件管线（位置 A）：
        // 审批校验的是基线字节（在上面的审批关卡），管线跑的是审批通过的字节，
        // Mixin 仍最后 —— 不违背"审批校验基线字节、Mixin 不能先于审批"。
        // 仅 Forge 房间激活时注入管线；Fabric 房间 forgePipeline 为 null，原样返回。
        Object pipeline = forgePipeline;
        if (pipeline != null) {
            try {
                data = (byte[]) pipeline.getClass()
                        .getMethod("transform", String.class, byte[].class)
                        .invoke(pipeline, name.replace('.', '/'), data);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                // 已通过审批的字节在官方变换件上失败，属接线问题（L4）
                throw new IllegalStateException("共享父 Forge 变换件失败: " + name, cause);
            } catch (ReflectiveOperationException e) {
                // 管线句柄上找不到 transform 方法，属接线问题（L4）
                throw new IllegalStateException("共享父 Forge 变换件调用失败: " + name, e);
            }
        }

        // 审批与官方管线之后再织入：Mixin 始终最后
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
                    java.util.zip.ZipFile opened =
                            new java.util.zip.ZipFile(path.toFile());
                    // M05-001 修复：并发下两个线程可能同时开同一 jar，
                    // putIfAbsent 让先入者生效，晚到的把自己刚开的句柄
                    // 关掉——旧实现直接 put 覆盖，被覆盖的 ZipFile 从此
                    // 无人释放，句柄随类数泄漏
                    java.util.zip.ZipFile raced = jarCache.putIfAbsent(key, opened);
                    if (raced != null) {
                        try {
                            opened.close();
                        } catch (java.io.IOException ignoredClose) {
                            // 关闭失败只剩句柄回收兜底，不再放大故障
                        }
                        zip = raced;
                    } else {
                        zip = opened;
                    }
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
            // M05-008 修复：读取失败（jar 损坏 / IO 错误 / URI 非法）与
            // "条目不存在"不再不可区分——失败必须可见（带 URL 与原因），
            // 排查时才能分清模组缺口与磁盘/加载器故障。返回语义保持
            // "按没有处理，找下一个 URL"，属 findClass 的正常收敛，
            // 不属于 07 号文档禁止的静默吞异常
            System.err.println("[NewFog] 警告: 共享层资源读取失败（按缺失继续）: "
                    + url + " / " + resourcePath + "，原因: " + e);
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
