package com.newfogl.loader.mixin;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.service.IAdviceProvider;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IFeatureValidator;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * NewFogMixinService - 给 sponge-mixin 提供 NewFog 的类与字节来源
 *
 * 文档依据：11 号文档 3.3 节（原版类修改权归 NewFog）、3.6 节（定义前审批）、
 *           5.1 节交付 6（TransformTrial 支持 Mixin 试用）
 *
 * 职责：
 *   · 告诉 Mixin 用哪个类加载器找类（本房间的环境类加载器）
 *   · 提供目标类与混入类的字节（内存来源优先，其次类加载器资源）
 *   · 提供 Mixin 需要的空实现：类追踪、审计、转换器链
 *
 * 不负责：
 *   · 启动 Mixin 引擎（由 MixinEngine 负责）
 *   · 注入点的试用与裁决（后续接入审批单）
 *
 * 依赖：
 *   · sponge-mixin 的 MixinServiceAbstract - 服务基类
 *   · 环境类加载器 - 查类与读资源的入口
 *
 * 被依赖：
 *   · MixinEngine - 初始化前调用 configure
 *   · sponge-mixin - 通过 META-INF/services 发现本服务
 *
 * 为什么必须自己实现：
 *   sponge-mixin 自带的服务都绑定 LaunchWrapper / ModLauncher / Knot，
 *   NewFog 的环境是普通 URLClassLoader 之上的兄弟加载器，没有这些宿主。
 *
 * 注册方式：
 *   META-INF/services/org.spongepowered.asm.service.IMixinService
 *   指向本类，由 MixinService 的 ServiceLoader 发现。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NewFogMixinService extends MixinServiceAbstract {

    /** 字节来源：内部名（net/minecraft/...）→ 类字节，可为空 */
    public interface ByteSource {

        /**
         * 读类字节
         *
         * @param internalName 类内部名
         * @return 字节；没有返回 null
         */
        byte[] bytesOf(String internalName);
    }

    /** Mixin 找类用的加载器 */
    private static volatile ClassLoader gameLoader = ClassLoader.getSystemClassLoader();
    /** 内存字节来源；内存没有时回退到类加载器资源 */
    private static volatile ByteSource byteSource = name -> null;

    /** 配置资源覆盖：让 Mixin 读到改写后的配置（例如把 plugin 换成守卫类） */
    private static final java.util.concurrent.ConcurrentHashMap<String, byte[]> OVERLAYS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 登记一份要覆盖的配置资源
     *
     * 说明：
     *   · Mixin 只通过本服务的 getResourceAsStream 读配置，覆盖在这里最稳
     *   · 覆盖只影响读取，不改动 jar 里的原始文件
     *
     * @param name  资源名（配置在 jar 内的路径）
     * @param bytes 覆盖内容
     */
    public static void putOverlay(String name, byte[] bytes) {
        if (name == null || bytes == null) {
            throw new IllegalArgumentException("覆盖资源名与内容不能为空");
        }
        OVERLAYS.put(name, bytes);
    }

    /** 已登记为无效的类（Mixin 自己判断用） */
    private final Set<String> invalidClasses = ConcurrentHashMap.newKeySet();

    /** findLoadedClass 的反射句柄缓存 */
    private static volatile java.lang.reflect.Method findLoadedClass;

    /** 主容器；Mixin 平台管理器要求非空，否则初始化直接 NPE */
    private final Container primaryContainer = new Container();

    /**
     * 配置类与字节来源
     *
     * 必须在 MixinBootstrap.init() 之前调用。
     *
     * 文档依据：11 号文档 5.1 节交付 6（Mixin 试用）
     *
     * @param loader 本房间的环境类加载器
     * @param source 字节来源，可为空
     */
    public static void configure(ClassLoader loader, ByteSource source) {
        if (loader != null) {
            gameLoader = loader;
        }
        byteSource = source == null ? (name -> null) : source;
    }

    @Override
    public String getName() {
        return "NewFog";
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public IClassProvider getClassProvider() {
        return new Provider();
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return new Bytecode();
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return new Transformers();
    }

    @Override
    public IClassTracker getClassTracker() {
        return new Tracker();
    }

    @Override
    public IMixinAuditTrail getAuditTrail() {
        // 本阶段不做审计落盘；返回 null 时 Mixin 会跳过审计
        return null;
    }

    @Override
    public IFeatureValidator getFeatureValidator() {
        return IFeatureValidator.ALLOW_ALL;
    }

    @Override
    public IAdviceProvider getAdviceProvider() {
        return IAdviceProvider.GENERIC;
    }

    /**
     * 最低兼容级别
     *
     * 1.20.1 的类文件是 61（Java 17），默认的 JAVA_6 会让配置按低级别处理。
     *
     * @return Java 17
     */
    @Override
    public MixinEnvironment.CompatibilityLevel getMinCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_17;
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMaxCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_17;
    }

    @Override
    public Collection<String> getPlatformAgents() {
        return Collections.emptyList();
    }

    @Override
    public IContainerHandle getPrimaryContainer() {
        return primaryContainer;
    }

    @Override
    public Collection<IContainerHandle> getMixinContainers() {
        return Collections.emptyList();
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        byte[] overlay = name == null ? null : OVERLAYS.get(name);
        if (overlay != null) {
            return new java.io.ByteArrayInputStream(overlay);
        }
        return gameLoader.getResourceAsStream(name);
    }

    /**
     * 用控制台日志，默认的 Default Logger 会把所有信息丢掉
     *
     * @param name 日志名
     * @return 控制台日志
     */
    @Override
    protected org.spongepowered.asm.logging.ILogger createLogger(String name) {
        return new org.spongepowered.asm.logging.LoggerAdapterConsole(name);
    }

    /**
     * ClassLoader.findLoadedClass 的反射句柄（只查已加载表，不触发加载）
     *
     * @return 方法；拿不到返回 null
     */
    private static java.lang.reflect.Method findLoadedClassMethod() {
        if (findLoadedClass == null) {
            try {
                java.lang.reflect.Method method = ClassLoader.class
                        .getDeclaredMethod("findLoadedClass", String.class);
                method.setAccessible(true);
                findLoadedClass = method;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return findLoadedClass;
    }

    /**
     * 类加载
     */
    private static final class Provider implements IClassProvider {

        @Override
        public URL[] getClassPath() {
            return new URL[0];
        }

        @Override
        public Class<?> findClass(String name) throws ClassNotFoundException {
            return gameLoader.loadClass(name);
        }

        @Override
        public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
            return Class.forName(name, initialize, gameLoader);
        }

        @Override
        public Class<?> findAgentClass(String name, boolean initialize)
                throws ClassNotFoundException {
            return Class.forName(name, initialize, gameLoader);
        }
    }

    /**
     * 字节读取
     */
    private static final class Bytecode implements IClassBytecodeProvider {

        @Override
        public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
            return getClassNode(name, false, 0);
        }

        @Override
        public ClassNode getClassNode(String name, boolean runTransformers)
                throws ClassNotFoundException, IOException {
            return getClassNode(name, runTransformers, 0);
        }

        @Override
        public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags)
                throws ClassNotFoundException, IOException {
            String internal = name.replace('.', '/');
            byte[] bytes = byteSource.bytesOf(internal);
            if (bytes == null) {
                try (InputStream in = gameLoader.getResourceAsStream(internal + ".class")) {
                    if (in != null) {
                        bytes = in.readAllBytes();
                    }
                }
            }
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            ClassReader reader = new ClassReader(bytes);
            ClassNode node = new ClassNode();
            // runTransformers 由 NewFog 的转换链在更外层处理，这里不重复套用
            reader.accept(node, readerFlags);
            return node;
        }
    }

    /**
     * 转换器链：NewFog 直接调用 MixinTransformer，不经过宿主注册表
     */
    private static final class Transformers implements ITransformerProvider {

        @Override
        public Collection<ITransformer> getTransformers() {
            return Collections.emptyList();
        }

        @Override
        public Collection<ITransformer> getDelegatedTransformers() {
            return Collections.emptyList();
        }

        @Override
        public void addTransformerExclusion(String name) {
            // 无宿主转换链，不需要排除
        }
    }

    /**
     * 类追踪
     */
    private final class Tracker implements IClassTracker {
        @Override
        public void registerInvalidClass(String className) {
            invalidClasses.add(className);
        }

        @Override
        public boolean isClassLoaded(String className) {
            // 不能调用 Class.forName：那会把类真的加载进来，
            // Mixin 随后会判定 "target was loaded too early" 并拒绝注入
            ClassLoader current = gameLoader;
            while (current != null) {
                try {
                    java.lang.reflect.Method find = findLoadedClassMethod();
                    if (find != null && find.invoke(current, className) != null) {
                        return true;
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return false;
                }
                current = current.getParent();
            }
            return false;
        }

        @Override
        public String getClassRestrictions(String className) {
            return "";
        }
    }

    /**
     * Mixin 平台容器
     *
     * MixinPlatformManager.init() 会无条件调用 handle.getNestedContainers()，
     * 返回 null 会直接 NPE；这里最小实现成"一个没有嵌套内容的容器"。
     */
    private static final class Container implements IContainerHandle {

        @Override
        public String getAttribute(String name) {
            return null;
        }

        @Override
        public Collection<IContainerHandle> getNestedContainers() {
            return Collections.emptyList();
        }

        @Override
        public String getId() {
            return "newfog";
        }

        @Override
        public String getDescription() {
            return "NewFog environment";
        }
    }
}
