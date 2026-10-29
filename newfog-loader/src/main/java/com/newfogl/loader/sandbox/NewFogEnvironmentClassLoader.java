package com.newfogl.loader.sandbox;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * NewFogEnvironmentClassLoader - 单个加载器环境
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、3.2 节（类加载器职责）
 *
 * 职责：
 *   · 每家一个实例，父加载器统一是 NewFogSharedClassLoader
 *   · 环境私有类子优先，共享白名单与 JDK 类父优先
 *   · 禁止定义 net.minecraft.* 与共享白名单里的类
 *   · 提供切换线程上下文类加载器的辅助方法
 *
 * 不负责：
 *   · 共享层定义（由 NewFogSharedClassLoader 负责）
 *   · 跨环境交互（第一阶段不做，后续走共享层类型）
 *   · 模组扫描与入口调用（由 bootstrap\ModDiscovery 负责）
 *
 * 被依赖：
 *   · GameBootstrap - 为 Forge、NeoForge、Fabric、NewFog 各建一个实例
 *
 * 兄弟关系：
 *   · 三家环境的 parent 相同，彼此不可见
 *   · 日志名保留 NewFogSandboxClassLoader-<Forge|NeoForge|Fabric|NewFog>-1
 *
 * 第一阶段降级：
 *   · 共享父还没有共享层类路径，fabric-api 等共享 API 暂时允许环境自己定义
 *   · 接入共享层后把 ALLOW_SHARED_FALLBACK 改为 false，恢复“禁止定义共享类”
 */
public class NewFogEnvironmentClassLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    /**
     * 第一阶段降级开关。
     *
     * 共享父加载器还没有共享层类路径，若严格禁止环境定义共享类，
     * fabric-api 的 transfer/item/lookup API 会加载失败。
     * 接入共享层后改为 false，环境加载器将只允许父加载器定义共享类。
     */
    private static final boolean ALLOW_SHARED_FALLBACK = true;

    private final String environmentName;
    private final List<String> loadedClasses;

    /**
     * @param environmentName 日志名，例如 NewFogSandboxClassLoader-Forge-1
     * @param urls            本环境的模组与私有库路径
     * @param parent          共享父加载器，三家环境必须传同一个实例
     */
    public NewFogEnvironmentClassLoader(String environmentName,
                                        URL[] urls,
                                        NewFogSharedClassLoader parent) {
        super(urls, parent);
        this.environmentName = environmentName;
        this.loadedClasses = Collections.synchronizedList(new ArrayList<>());
    }

    public String getEnvironmentName() {
        return environmentName;
    }

    /**
     * 本环境自己加载的类列表（调试用）
     */
    public List<String> getLoadedClasses() {
        synchronized (loadedClasses) {
            return new ArrayList<>(loadedClasses);
        }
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

            // 2. 共享类与 JDK 类 → 父优先，环境不能自己定义
            if (NewFogSharedClassLoader.isParentFirst(name)) {
                return loadFromParentOrFallback(name, resolve);
            }

            // 3. 环境私有类 → 子优先，本环境先找
            try {
                Class<?> c = findClass(name);
                loadedClasses.add(name);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            } catch (ClassNotFoundException e) {
                // 4. 本环境没有 → 交给共享父加载器
                return loadFromParent(name, resolve);
            }
        }
    }

    /**
     * 父优先类的加载入口
     *
     * 第一阶段允许共享类回退到本环境定义，回退范围不含 JDK 类：
     * JDK 类缺失属于运行环境问题，必须原样抛出。
     */
    private Class<?> loadFromParentOrFallback(String name, boolean resolve)
            throws ClassNotFoundException {
        try {
            return loadFromParent(name, resolve);
        } catch (ClassNotFoundException e) {
            if (!ALLOW_SHARED_FALLBACK || !isFallbackAllowed(name)) {
                throw e;
            }

            // 第一阶段降级：共享父还没有共享类路径，
            // 只允许 Fabric API 这类共享接口由环境自己定义
            Class<?> c = findClass(name);
            loadedClasses.add(name);
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    /**
     * 交给共享父加载器解析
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

    /**
     * 第一阶段允许回退的共享类范围
     *
     * 只限 Fabric API：这些接口在 fabric-api 模组 jar 里，共享父暂时没有类路径。
     * 原版类、Mixin、NewFog 类和 Forge/NeoForge 能力包必须由父提供，
     * 缺失时直接报错，不能让环境从模组 jar 里补一份。
     */
    private static boolean isFallbackAllowed(String className) {
        return className.startsWith("net.fabricmc.api.")
                || className.startsWith("net.fabricmc.fabric.api.");
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        // 第二阶段收紧后，即使有调用方绕过 loadClass，也不能在这里定义共享类
        if (!ALLOW_SHARED_FALLBACK
                && NewFogSharedClassLoader.isParentFirst(name)) {
            throw new ClassNotFoundException(
                    name + "（共享类只能由共享父加载器定义）");
        }
        return super.findClass(name);
    }

    /**
     * 把本环境设为当前线程的上下文类加载器
     *
     * 模组初始化前调用，保证模组里的 ServiceLoader、反射和资源查找
     * 优先落到本环境。
     *
     * @return 切换前的上下文类加载器，供恢复使用
     */
    public ClassLoader applyContextClassLoader() {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(this);
        return previous;
    }

    /**
     * 恢复线程上下文类加载器
     *
     * @param previous applyContextClassLoader 返回的旧值；可以为 null
     */
    public static void restoreContextClassLoader(ClassLoader previous) {
        Thread.currentThread().setContextClassLoader(previous);
    }

    @Override
    public String toString() {
        return environmentName;
    }
}
