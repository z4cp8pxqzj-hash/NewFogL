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
 *   · 共享父还没有共享层类路径，加载器自己的 API（Forge / NeoForge 能力包、
 *     Mixin、Fabric API）暂时允许环境从自己的库 jar 里定义
 *   · 原版类（net.minecraft / com.mojang）永远不允许环境定义，一律拦截，
 *     这就是"由 NewFog 预检决定放行或拦截"的落点
 *   · 接入共享层类路径后把 ALLOW_SHARED_FALLBACK 改为 false，
 *     届时只放行审批单里点名的类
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

    /** 转换审批决策最多逐条打印多少行，避免刷屏 */
    private static final int MAX_DECISION_REPORTS = 20;

    private final String environmentName;
    private final List<String> loadedClasses;

    private final Object decisionLock = new Object();
    private int decisionReported = 0;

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
     * 第一阶段允许共享类回退到本环境定义，但原版类绝不回退：
     * 那是 coremod 改写的入口，必须由预检决定放行还是拦截。
     * JDK 类缺失属于运行环境问题，同样原样抛出。
     */
    private Class<?> loadFromParentOrFallback(String name, boolean resolve)
            throws ClassNotFoundException {
        try {
            return loadFromParent(name, resolve);
        } catch (ClassNotFoundException e) {
            // 原版类只能由共享父定义：模组 jar 里带一份改写过的原版类时，
            // 这里就是预检的拦截点，第一阶段一律拦截
            if (NewFogSharedClassLoader.isVanillaClass(name)) {
                reportDecision(false, name);
                throw e;
            }

            if (!ALLOW_SHARED_FALLBACK) {
                throw e;
            }

            // 第一阶段降级：加载器 API（Forge/NeoForge 能力包、Mixin）住在
            // 房间自己的库 jar 里，共享父没有这些类，只能由本环境定义
            reportDecision(true, name);
            Class<?> c = findClass(name);
            loadedClasses.add(name);
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    /**
     * 记录一次转换审批决策
     *
     * 与 11 号文档 3.3 节的审批单对应：第一阶段没有审批单，
     * 规则固定为"原版类拦截、加载器 API 放行"，只把决策打到日志里，
     * 供排查"某个模组为什么没生效"
     *
     * @param allowed 是否放行
     * @param name    类名
     */
    private void reportDecision(boolean allowed, String name) {
        synchronized (decisionLock) {
            decisionReported++;
            if (decisionReported > MAX_DECISION_REPORTS) {
                return;
            }
            if (decisionReported == MAX_DECISION_REPORTS) {
                System.out.println("[NewFog] " + environmentName
                        + " 审批记录已达 " + MAX_DECISION_REPORTS + " 条，后续不再逐条打印");
                return;
            }
        }
        System.out.println("[NewFog] 预检" + (allowed ? "放行" : "拦截") + " "
                + name + "（" + environmentName + "）");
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
     * 原版类、Mixin 与加载器能力包都要先在父里找，父里没有才回到本环境：
     *   · net.minecraft / com.mojang：永远不回退，由共享父唯一提供
     *   · org.spongepowered.asm、Forge / NeoForge 能力包、Fabric API：
     *     这些类住在加载器自己的库 jar 里，第一阶段允许环境定义
     *
     * 接入共享层类路径后，这里会改成读取审批单。
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        // 即使有调用方绕过 loadClass 直接 findClass，也不能在这里定义原版类
        if (NewFogSharedClassLoader.isVanillaClass(name)) {
            reportDecision(false, name);
            throw new ClassNotFoundException(
                    name + "（原版类只能由共享父加载器定义）");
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
