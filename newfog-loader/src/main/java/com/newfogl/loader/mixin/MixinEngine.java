package com.newfogl.loader.mixin;

import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * MixinEngine - 在 NewFog 进程里启动 sponge-mixin
 *
 * 文档依据：11 号文档 5.1 节交付 6（TransformTrial 支持 Mixin 试用）、
 *           3.3 节（Mixin 属于原版类修改，必须经 NewFog）
 *
 * 职责：
 *   · 初始化 Mixin 引擎（服务、环境、转换器）
 *   · 登记 mixin 配置
 *   · 对给定类字节应用 Mixin，返回新字节
 *
 * 不负责：
 *   · 直接改类加载器（由调用方在 defineClass 之前调用 transform）
 *   · 注入点试用与审批（后续接入审批单）
 *   · refmap 生成（预转换阶段已改写 refmap，运行时按环境设置生效）
 *
 * 依赖：
 *   · NewFogMixinService - 提供类加载器、字节来源与类追踪
 *   · NewFogGlobalPropertyService - Mixin 启动期的键值存储
 *   · NewFogMixinErrorHandler - 把注入错误升级为拒绝
 *
 * 被依赖：
 *   · GameBootstrap - 房间初始化前接入引擎、登记配置
 *   · NewFogEnvironmentClassLoader - defineClass 之前调用 transform
 *
 * 为什么不让宿主自己找转换器：
 *   NewFog 的环境加载器是普通 URLClassLoader 之上的兄弟加载器，
 *   没有 LaunchWrapper / ModLauncher 的注册表，只能直接持有 MixinTransformer。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinEngine {

    /** 已登记配置 */
    private static final List<String> CONFIGURATIONS = new ArrayList<>();

    /** Mixin 转换器；初始化后非空 */
    private static IMixinTransformer transformer;

    /** 已绑定的类加载器；换加载器必须失败，否则会在错误的房间里注入 */
    private static ClassLoader initializedLoader;

    /** 需要过 Mixin 的类（内部名）；为空表示不按名单过滤 */
    private static volatile java.util.Set<String> targets = java.util.Set.of();

    private MixinEngine() {
    }

    /**
     * 初始化引擎（不过滤目标，调用方自行判断）
     *
     * 文档依据：11 号文档 5.1 节交付 6（Mixin 试用）
     *
     * @param loader 本房间的环境类加载器
     * @param source 类字节来源，可为空
     * @throws IllegalStateException 转换器创建失败时
     */
    public static void initialize(ClassLoader loader, NewFogMixinService.ByteSource source) {
        initialize(loader, source, java.util.Set.of());
    }

    /**
     * 初始化引擎并限定目标类
     *
     * 文档依据：11 号文档 5.1 节交付 6（Mixin 试用）、3.6 节（按审批单执行）
     *
     * @param loader  本房间的环境类加载器
     * @param source  类字节来源，可为空
     * @param targets 需要过 Mixin 的类内部名；为空表示不过滤
     * @throws IllegalStateException 转换器创建失败时
     */
    public static synchronized void initialize(ClassLoader loader,
                                               NewFogMixinService.ByteSource source,
                                               java.util.Set<String> targets) {
        MixinEngine.targets = targets == null ? java.util.Set.of() : java.util.Set.copyOf(targets);
        if (transformer != null) {
            if (loader != null && initializedLoader != null && loader != initializedLoader) {
                throw new IllegalStateException(
                        "Mixin 引擎已绑定另一个类加载器，不能换房间重复初始化");
            }
            return;
        }

        NewFogMixinService.configure(loader, source);
        // 必须在 MixinBootstrap.init() 之前登记：环境初始化时会收集错误处理器，
        // 之后再登记就不会进入已建好的处理器列表
        Mixins.registerErrorHandlerClass(NewFogMixinErrorHandler.class.getName());
        MixinBootstrap.init();

        MixinEnvironment environment = MixinEnvironment.getDefaultEnvironment();
        environment.setSide(MixinEnvironment.Side.CLIENT);

        // NewFog 的规则是"要么整条生效，要么拒绝"（11 号文档 3.3 / 3.5）。
        // 根因：Mixin 的 TargetSelectors.validate 只有在 DEBUG_INJECTORS 打开时
        // 才会对"一个注入点都没命中"抛错，否则静默跳过、返回合并了一半的类；
        // 错误处理器拿不到这个错误，注册了也不会被调用。
        environment.setOption(MixinEnvironment.Option.DEBUG_INJECTORS, true);
        MixinEnvironment.getCurrentEnvironment()
                .setOption(MixinEnvironment.Option.DEBUG_INJECTORS, true);

        Object active = environment.getActiveTransformer();
        if (active instanceof IMixinTransformer) {
            transformer = (IMixinTransformer) active;
        } else {
            // MixinBootstrap 只装环境，不装转换器；工厂类本身是包私有，走反射拿接口实例
            transformer = createTransformer();
            environment.setActiveTransformer(transformer);
        }

        initializedLoader = loader;
        System.out.println("[NewFog] Mixin 引擎已就绪: " + MixinEnvironment.getCompatibilityLevel()
                + "，环境 " + environment.getPhase());
    }

    /**
     * 创建 Mixin 转换器
     *
     * MixinTransformer 与它的 Factory 都是包私有类，只能反射创建，
     * 再通过公开的 IMixinTransformerFactory 接口拿实例。
     *
     * @return 转换器
     */
    private static IMixinTransformer createTransformer() {
        try {
            Class<?> factoryClass = Class.forName(
                    "org.spongepowered.asm.mixin.transformer.MixinTransformer$Factory");
            java.lang.reflect.Constructor<?> constructor = factoryClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            IMixinTransformerFactory factory = (IMixinTransformerFactory) constructor.newInstance();
            return factory.createTransformer();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法创建 Mixin 转换器: " + e, e);
        }
    }

    /**
     * 登记一份 mixin 配置
     *
     * 配置登记到 DEFAULT 环境：MixinBootstrap.init() 会把当前线程推进到 PREINIT，
     * 只在 PREINIT 里登记会导致真正转换时找不到配置。
     *
     * 文档依据：11 号文档 5.1 节交付 6（Mixin 试用）
     *
     * @param name 配置在类加载器里可找到的名字，如 sodium.mixins.json
     * @throws IllegalStateException 引擎尚未初始化时
     */
    public static synchronized void addConfiguration(String name) {
        if (transformer == null) {
            throw new IllegalStateException("Mixin 引擎尚未初始化");
        }
        // 登记到当前环境：MixinBootstrap.init() 结束后当前线程是 PREINIT，
        // 静态 Mixins.addConfiguration 会挂到 DEFAULT，转换时选不中
        MixinEnvironment.getCurrentEnvironment().addConfiguration(name);
        CONFIGURATIONS.add(name);
    }

    /**
     * 这个类是否需要过 Mixin
     *
     * 名单为空时返回 false：没有审批单或没有目标时，类加载路径完全不受影响。
     *
     * 文档依据：11 号文档 3.6 节（运行期按审批单执行）
     *
     * @param internalName 类内部名
     * @return 需要处理返回 true
     */
    public static boolean shouldTransform(String internalName) {
        return transformer != null && !targets.isEmpty()
                && (targets.contains(internalName)
                || targets.contains(internalName.replace('/', '.')));
    }

    /**
     * 对类字节应用 Mixin
     *
     * 文档依据：11 号文档 3.3 节（原版类修改必须经 NewFog）、5.1 节交付 6
     *
     * @param internalName 类内部名
     * @param bytes        原始字节
     * @return 应用后的字节；没有匹配的 mixin 时返回原字节
     * @throws IllegalStateException 引擎尚未初始化时
     * @throws org.spongepowered.asm.mixin.throwables.MixinError 注入点不成立被拒绝时
     */
    public static byte[] transform(String internalName, byte[] bytes) {
        if (transformer == null) {
            throw new IllegalStateException("Mixin 引擎尚未初始化");
        }
        // Mixin 的 transformClassBytes 以点分名匹配 @Mixin 目标
        String dotted = internalName.replace('/', '.');
        return transformer.transformClassBytes(dotted, dotted, bytes);
    }

    /**
     * 是否有 mixin 会作用到这个类
     *
     * 文档依据：11 号文档 3.6 节（运行期按审批单执行）
     *
     * @param internalName 类内部名
     * @return 会作用返回 true
     */
    public static boolean couldTransform(String internalName) {
        if (transformer == null) {
            return false;
        }
        // 与 transform 一致：Mixin 内部按点分名登记目标
        String dotted = internalName.replace('/', '.');
        return transformer.couldTransformClass(
                MixinEnvironment.getCurrentEnvironment(), dotted);
    }

    /**
     * 已登记的配置
     *
     * @return 配置名列表
     */
    public static List<String> configurations() {
        return List.copyOf(CONFIGURATIONS);
    }

    /**
     * 引擎是否已初始化
     *
     * @return 已初始化返回 true
     */
    public static boolean isReady() {
        return transformer != null;
    }
}
