package com.newfogl.loader.sandbox;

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
 *   · 持有共享层类路径，后续由它唯一定义原版类、补丁类、共享接口与 Mixin 运行时
 *   · 集中维护共享白名单，供环境加载器查询，避免前缀散落在多个类里
 *   · 共享类父优先；非共享类只交给父加载器，本加载器不越权定义
 *
 * 不负责：
 *   · 环境隔离（由 NewFogEnvironmentClassLoader 负责）
 *   · 模组扫描与入口调用（由 bootstrap\ModDiscovery 负责）
 *   · 转换管线与审批关卡（第二阶段接入，本阶段只留位置）
 *
 * 被依赖：
 *   · NewFogEnvironmentClassLoader - 作为三家环境的共同父加载器
 *   · GameBootstrap - 创建唯一实例
 *
 * 第一阶段说明：
 *   · 共享层类路径允许为空，此时共享类仍由系统类加载器提供
 *   · findClass 暂不定义类，等共享层类路径与转换管线接入后再实现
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
            // 这些类型必须全局唯一，不能让环境从模组 jar 里再定义一份
            "net.fabricmc.api."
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

    /**
     * @param sharedName 日志名，建议使用 NewFogSharedClassLoader-1
     * @param sharedUrls 共享层类路径；第一阶段允许为空
     * @param parent     父加载器，通常是系统类加载器
     */
    public NewFogSharedClassLoader(String sharedName,
                                   URL[] sharedUrls,
                                   ClassLoader parent) {
        super(parent);
        this.sharedName = sharedName;
        this.sharedUrls = sharedUrls == null ? new URL[0] : sharedUrls.clone();
        this.definedClasses = Collections.synchronizedList(new ArrayList<>());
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
                    definedClasses.add(name);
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
        // 第一阶段：共享层类路径与转换管线尚未接入，本加载器不定义任何类。
        // 共享类仍由系统类加载器提供；第二阶段在这里读取 sharedUrls，
        // 走“读取字节 → 转换 → 审批 → defineClass”的流程。
        throw new ClassNotFoundException(name + "（共享层尚未接入类路径）");
    }

    @Override
    public String toString() {
        return sharedName;
    }
}
