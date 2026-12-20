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

    /**
     * 确保当前环境是客户端侧别
     *
     * 说明：
     *   · 侧别是按环境对象保存的，阶段推进后新环境默认 UNKNOWN
     *   · 不设的后果是 client 段混入被整批跳过，且只留一条 WARN
     *   · 每次转换前都设一次，开销是一次字段写入，换来确定性
     */
    private static void ensureClientSide() {
        try {
            MixinEnvironment.getCurrentEnvironment().setSide(MixinEnvironment.Side.CLIENT);
        } catch (Throwable t) {
            // 环境切换由 Mixin 管理，这里读不到不是致命问题；
            // 但必须报出来，否则侧别问题会再次静默消失
            System.out.println("[NewFog] 警告: 无法设置 Mixin 侧别: " + t);
        }
    }

    /**
     * 是否正在做配置选择
     *
     * 选择过程中会回调插件，插件可能加载类；那些类一旦走进
     * shouldTransform → couldTransform 就会触发第二轮选择。
     * Mixin 自己的重入保护在这种嵌套下会让一部分配置停在"未访问"，
     * 结果是它们永远不会生效。这里用显式状态把嵌套请求挡掉。
     */
    private static volatile boolean selecting;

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
     * 适用边界（M06-006）：引擎与 NewFogMixinService 持有静态全局状态，
     * 本进程模型是"每 JVM 单房间"——不支持同进程跨房间重复初始化；
     * 换加载器初始化直接按 L4 拒绝。
     *
     * 重入语义（M06-007 修复）：先做加载器一致性校验、再改任何静态字段，
     * 校验失败时引擎保持原状态不残留半重置；同加载器重入仅按调用方
     * 传入的最新名单更新目标过滤，已登记配置保留（sponge-mixin 的
     * 配置登记是单向的，清掉只会在环境里留下悬空引用）。
     *
     * @param loader  本房间的环境类加载器
     * @param source  类字节来源，可为空
     * @param targets 需要过 Mixin 的类内部名；为空表示不过滤
     * @throws IllegalStateException 转换器创建失败，或换加载器重复初始化
     */
    public static synchronized void initialize(ClassLoader loader,
                                               NewFogMixinService.ByteSource source,
                                               java.util.Set<String> targets) {
        // M06-007：校验先行——异常路径不允许改动任何静态状态
        if (transformer != null) {
            if (loader != null && initializedLoader != null && loader != initializedLoader) {
                throw new IllegalStateException(
                        "Mixin 引擎已绑定另一个类加载器，不能换房间重复初始化");
            }
            // 同加载器重入：只更新名单，校验通过后才落静态字段
            MixinEngine.targets = targets == null
                    ? java.util.Set.of() : java.util.Set.copyOf(targets);
            return;
        }

        MixinEngine.targets = targets == null ? java.util.Set.of() : java.util.Set.copyOf(targets);

        NewFogMixinService.configure(loader, source);
        // 必须在 MixinBootstrap.init() 之前登记：环境初始化时会收集错误处理器，
        // 之后再登记就不会进入已建好的处理器列表
        Mixins.registerErrorHandlerClass(NewFogMixinErrorHandler.class.getName());
        MixinBootstrap.init();

        // M06-016：服务唯一性核对。sponge-mixin 自带面向 LaunchWrapper /
        // ModLauncher 的 IMixinService 与 IGlobalPropertyService，ServiceLoader
        // 枚举全部服务后取首个 isValid() 为 true 者。一旦选中默认服务，
        // 类查找与资源读取会走宿主实现（红线 1：NewFog 不允许借用官方启动管线），
        // 表现是"Mixin 好像生效了但字节来源不对"。核对不上按 L4 上抛（退出码 5），
        // 不降级——文档 11 号 3.3 节要求原版类修改权归 NewFog
        String service = org.spongepowered.asm.service.MixinService.getService().getName();
        if (!"NewFog".equals(service)) {
            throw new IllegalStateException(
                    "Mixin 服务选中了 " + service + "，不是 NewFog（服务唯一性不成立）");
        }

        MixinEnvironment environment = MixinEnvironment.getDefaultEnvironment();
        environment.setSide(MixinEnvironment.Side.CLIENT);
        // MixinBootstrap.init() 会把当前线程推进到 PREINIT，选配置用的是"当前环境"。
        // 只给 DEFAULT 环境设侧别，PREINIT 仍然是 UNKNOWN，client 段混入会在
        // 选择阶段被当成"侧别未知"整批跳过（日志里的 unable to detect the current side）
        MixinEnvironment.getCurrentEnvironment().setSide(MixinEnvironment.Side.CLIENT);

        // NewFog 的规则是"要么整条生效，要么拒绝"（11 号文档 3.3 / 3.5）。
        // 根因：Mixin 的 TargetSelectors.validate 只有在 DEBUG_INJECTORS 打开时
        // 才会对"一个注入点都没命中"抛错，否则静默跳过、返回合并了一半的类；
        // 错误处理器拿不到这个错误，注册了也不会被调用。
        environment.setOption(MixinEnvironment.Option.DEBUG_INJECTORS, true);
        MixinEnvironment.getCurrentEnvironment()
                .setOption(MixinEnvironment.Option.DEBUG_INJECTORS, true);

        // 统一建材规格（你的坑 1/2）：显式把兼容级别钉在 JAVA_17（= 1.20.1 的
        // 官方编译目标）。CompatibilityLevel 决定 transformer 用的 ASM API 版本；
        // 不钉的话 ASM 取默认，JVM 17/21 上可能选错规格，出现
        // "Unsupported class file major version" 一类的"装不下"。
        // （注：Option.ASM 在本版本不存在，ASM 版本跟随 CompatibilityLevel。）
        try {
            MixinEnvironment.setCompatibilityLevel(MixinEnvironment.CompatibilityLevel.JAVA_17);
        } catch (Throwable t) {
            System.out.println("[NewFog] 警告: 显式设置 Mixin 兼容级别失败: " + t.getMessage());
        }

        // 能拆墙看管线（你的坑 11）：
        //   DUMP_TARGET_ON_FAILURE - 目标类织入失败时把原始/变换后字节 dump 下来
        //   DEBUG_EXPORT          - 织入成功的类也导出，方便对照"改前/改后"
        // 两者都落到 <workDir>/mixin-out 一类确定目录，失败时不用反编译就能看全。
        environment.setOption(MixinEnvironment.Option.DUMP_TARGET_ON_FAILURE, true);
        environment.setOption(MixinEnvironment.Option.DEBUG_EXPORT, true);
        MixinEnvironment.getCurrentEnvironment()
                .setOption(MixinEnvironment.Option.DUMP_TARGET_ON_FAILURE, true);
        MixinEnvironment.getCurrentEnvironment()
                .setOption(MixinEnvironment.Option.DEBUG_EXPORT, true);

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
        try {
            MixinEnvironment.getCurrentEnvironment().addConfiguration(name);
            CONFIGURATIONS.add(name);
        } catch (Throwable t) {
            // 配置登记失败等于这个模组的混入整份不生效，属于功能缺失：
            // 不静默跳过，直接炸（已按房间剔除别的加载器变体，留下的都是本房间该用的）
            throw new IllegalStateException("mixin 配置无效: " + name, t);
        }
    }

    /**
     * 这个类是否需要过 Mixin
     *
     * 文档依据：11 号文档 3.6 节（运行期按审批单执行）
     *
     * 说明：
     *   · 审批名单是"预检时就能解析出的目标"的快速通道
     *   · 名单之外还要问一次 Mixin：引导型模组的插件会在选中配置时
     *     动态登记混入（CustomSkinLoader 就是这种），这些目标不可能
     *     出现在预检名单里；审批关卡仍在 defineClass 之前校验基线字节
     *   · 引擎未初始化时返回 false，类加载路径完全不受影响
     *
     * @param internalName 类内部名
     * @return 需要处理返回 true
     */
    /**
     * 该目标是否在审批单的通过列表里
     *
     * 文档依据：11 号文档 3.3 节（只有通过审批的目标才允许被改造）
     *
     * 供 NewFogMixinErrorHandler 做逐条裁决：目标在通过列表里说明这条
     * mixin 本应生效，出错就是真错误，必须让加载失败；不在列表里说明
     * 它属于被拒步骤，Mixin 自己仍会尝试加载，此时按跳过处理，不能
     * 让整个进程失败。
     *
     * @param target 目标类名，点分或内部名均可
     * @return 在通过列表里返回 true
     */
    static boolean isApprovedTarget(String target) {
        if (target == null || target.isEmpty()) {
            return false;
        }
        java.util.Set<String> snapshot = targets;
        if (snapshot.isEmpty()) {
            return false;
        }
        String dotted = target.replace('/', '.');
        return snapshot.contains(target) || snapshot.contains(dotted);
    }

    public static boolean shouldTransform(String internalName) {
        if (transformer == null) {
            return false;
        }
        // 选择期间插件会加载自己的类；此时不能反过来再问一次 Mixin，
        // 否则会触发嵌套选择，把后面一半配置留在"未访问"
        if (selecting) {
            return false;
        }
        String dotted = internalName.replace('/', '.');
        if (!targets.isEmpty()
                && (targets.contains(internalName) || targets.contains(dotted))) {
            return true;
        }
        return couldTransform(internalName);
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
        ensureClientSide();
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
        ensureClientSide();
        // 与 transform 一致：Mixin 内部按点分名登记目标
        String dotted = internalName.replace('/', '.');
        final boolean outermost = !selecting;
        if (outermost) {
            selecting = true;
        }
        try {
            return transformer.couldTransformClass(
                    MixinEnvironment.getCurrentEnvironment(), dotted);
        } finally {
            if (outermost) {
                selecting = false;
            }
        }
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
     * 选择状态诊断
     *
     * 说明：
     *   · 登记成功不等于会被选中，Mixin 只处理环境匹配、且未处理过的配置
     *   · 这里把"还剩几份、其环境是否与当前环境同一实例"直接摊开，
     *     避免再靠猜判断"某份配置为什么没生效"
     *
     * @return 一行诊断文本
     */
    public static String selectionState() {
        if (transformer == null) {
            return "引擎未初始化";
        }
        try {
            java.util.Set<org.spongepowered.asm.mixin.transformer.Config> configs =
                    org.spongepowered.asm.mixin.Mixins.getConfigs();
            MixinEnvironment environment = MixinEnvironment.getCurrentEnvironment();
            String sample = "";
            int mismatched = 0;
            int checked = 0;
            java.lang.reflect.Field configField =
                    org.spongepowered.asm.mixin.transformer.Config.class.getDeclaredField("config");
            configField.setAccessible(true);
            for (org.spongepowered.asm.mixin.transformer.Config config : configs) {
                Object mixinConfig = configField.get(config);
                if (mixinConfig == null) {
                    continue;
                }
                java.lang.reflect.Field envField = mixinConfig.getClass().getDeclaredField("env");
                envField.setAccessible(true);
                Object env = envField.get(mixinConfig);
                checked++;
                if (env != environment) {
                    mismatched++;
                    if (sample.isEmpty()) {
                        sample = "，样例 " + config.getName() + " 环境="
                                + (env == null ? "null" : env.getClass().getSimpleName()
                                + "@" + Integer.toHexString(System.identityHashCode(env)));
                    }
                }
            }
            return "剩余待选 " + configs.size() + " 份，未访问 "
                    + org.spongepowered.asm.mixin.Mixins.getUnvisitedCount()
                    + "，环境不一致 " + mismatched + "/" + checked
                    + "，当前环境@" + Integer.toHexString(System.identityHashCode(environment))
                    + sample;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "诊断失败: " + e;
        }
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
