package com.newfogl.loader.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PluginGuard - 把模组的 mixin 插件包一层，隔离插件抛 Error
 *
 * 文档依据：11 号文档 3.3 节（配置解析失败只拦截该份配置）、
 *           用户策略（能适配的适配，其余的拦截并明确报错）
 *
 * 职责：
 *   · 作为配置里 "plugin" 的替身被 Mixin 实例化
 *   · 在 onLoad 里调用真正的插件，并把插件抛出的任何 Throwable
 *     转成 Exception，让 Mixin 只跳过这一份配置
 *   · 其余回调原样转发给真正的插件，行为不变
 *
 * 不负责：
 *   · 插件的业务逻辑（由真正的插件负责）
 *   · 配置读取与改写（由 GameBootstrap 负责登记改写后的配置）
 *
 * 为什么需要：
 *   · Mixin 选择配置时对每份配置只兜 Exception
 *   · 模组插件在 onLoad 里读 Forge 运行时（FMLPaths 等）经常抛
 *     ExceptionInInitializerError / ServiceConfigurationError，这些是 Error，
 *     会击穿 Mixin 的选择循环，把后面所有配置一起作废，
 *     连 Fabric 房间的 CustomSkinLoader 也跟着失效
 *   · 换成 Exception 后，Mixin 自己会打 "Failed to select mixin config"，
 *     只损失这一份配置
 *
 * 依赖：
 *   · sponge-mixin 的 IMixinConfigPlugin
 *
 * 被依赖：
 *   · GameBootstrap - 登记配置时把 plugin 换成本类并注册真正的插件实例
 *
 * 说明：
 *   · 用混入包名做键：Mixin 只会把 "package" 传给 onLoad，
 *     这也是唯一能识别"这份配置属于谁"的稳定信息
 *   · 同包多配置共享一个插件实例时不予替换（登记时就跳过），避免张冠李戴
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class PluginGuard implements IMixinConfigPlugin {

    /** 混入包名 → 真正的插件实例 */
    private static final Map<String, IMixinConfigPlugin> DELEGATES = new ConcurrentHashMap<>();

    /*
     * M06-020 修复的可见性计数：插件回调失败必须可数，事后能对账。
     * 审计建议中的"轨迹落盘/统一 logger"依赖 auditTrail 基建，
     * 属保留口径（由用户拍板），此处只做 stderr + 计数。
     */
    private static final AtomicInteger COUNT_ONLOAD = new AtomicInteger();
    private static final AtomicInteger COUNT_SHOULD_APPLY = new AtomicInteger();
    private static final AtomicInteger COUNT_ACCEPT_TARGETS = new AtomicInteger();
    private static final AtomicInteger COUNT_GET_MIXINS = new AtomicInteger();
    private static final AtomicInteger COUNT_PRE_APPLY = new AtomicInteger();
    private static final AtomicInteger COUNT_POST_APPLY = new AtomicInteger();

    /**
     * 插件回调拦截计数（诊断用）
     *
     * @return 顺序：onLoad、shouldApplyMixin、acceptTargets、getMixins、preApply、postApply
     */
    public static int[] interceptCounts() {
        return new int[]{
                COUNT_ONLOAD.get(), COUNT_SHOULD_APPLY.get(),
                COUNT_ACCEPT_TARGETS.get(), COUNT_GET_MIXINS.get(),
                COUNT_PRE_APPLY.get(), COUNT_POST_APPLY.get()};
    }

    /** 本实例包装的配置包名 */
    private String mixinPackage;

    /** 真正的插件；为 null 表示没有登记 */
    private IMixinConfigPlugin delegate;

    /**
     * 登记真正的插件实例
     *
     * 说明：
     *   · 同一个混入包可能被多份配置共用（例如 mixinsquared 的两份 init 配置）；
     *     只要插件是同一个类，共用同一个实例是安全且正确的
     *   · 包相同但插件类不同才拒绝：那时无法只凭包名判断该调谁
     *
     * @param mixinPackage 配置里的 package
     * @param plugin       插件实例
     * @return 可以套守卫返回 true
     */
    public static boolean register(String mixinPackage, IMixinConfigPlugin plugin) {
        if (mixinPackage == null || mixinPackage.isEmpty() || plugin == null) {
            return false;
        }
        IMixinConfigPlugin existing = DELEGATES.putIfAbsent(mixinPackage, plugin);
        return existing == null || existing.getClass() == plugin.getClass();
    }

    @Override
    public void onLoad(String mixinPackage) {
        this.mixinPackage = mixinPackage;
        this.delegate = DELEGATES.get(mixinPackage);
        if (delegate == null) {
            System.err.println("[NewFog] 警告: 包 " + mixinPackage
                    + " 没有登记插件实例，按空插件处理");
            return;
        }
        try {
            delegate.onLoad(mixinPackage);
        } catch (Throwable t) {
            // 关键动作：Error 转 Exception，只让这一份配置被 Mixin 跳过
            COUNT_ONLOAD.incrementAndGet();
            System.err.println("[NewFog] 拦截 mixin 配置（插件 " + delegate.getClass().getName()
                    + " 初始化失败，只跳过该配置）: " + t);
            throw new IllegalStateException(
                    "mixin 插件初始化失败: " + delegate.getClass().getName(), t);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return delegate == null ? null : delegate.getRefMapperConfig();
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (delegate == null) {
            return true;
        }
        try {
            return delegate.shouldApplyMixin(targetClassName, mixinClassName);
        } catch (Throwable t) {
            // 插件常用 Forge 运行时判断"前置模组在不在"（LoadingModList 等），
            // 沙盒里没有那套状态，抛的是 NPE/Error。这里只跳过这一条混入，
            // 不能让整份配置的 PREPARE 一起失败（其余混入本身是干净的）
            COUNT_SHOULD_APPLY.incrementAndGet();
            System.err.println("[NewFog] 跳过一条混入（插件判断失败 "
                    + delegate.getClass().getName() + "）: " + mixinClassName + "，" + t);
            return false;
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        if (delegate == null) {
            return;
        }
        try {
            delegate.acceptTargets(myTargets, otherTargets);
        } catch (Throwable t) {
            // 目标集合只是插件内部缓存，失败不影响其他配置
            COUNT_ACCEPT_TARGETS.incrementAndGet();
            System.err.println("[NewFog] 插件目标集合登记失败（忽略）: "
                    + delegate.getClass().getName() + "，" + t);
        }
    }

    @Override
    public List<String> getMixins() {
        if (delegate == null) {
            return null;
        }
        try {
            return delegate.getMixins();
        } catch (Throwable t) {
            // 插件想追加混入列表却失败：没有追加，原有的照常织入
            COUNT_GET_MIXINS.incrementAndGet();
            System.err.println("[NewFog] 插件追加混入列表失败（忽略）: "
                    + delegate.getClass().getName() + "，" + t);
            return null;
        }
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass,
                         String mixinClassName, IMixinInfo mixinInfo) {
        if (delegate == null) {
            return;
        }
        try {
            delegate.preApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        } catch (Throwable t) {
            // 织入前的回调失败只影响它自己想做的调整，不能打断本次织入
            COUNT_PRE_APPLY.incrementAndGet();
            System.err.println("[NewFog] 插件 preApply 失败（忽略）: "
                    + delegate.getClass().getName() + "，" + mixinClassName + "，" + t);
        }
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass,
                          String mixinClassName, IMixinInfo mixinInfo) {
        if (delegate == null) {
            return;
        }
        try {
            delegate.postApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        } catch (Throwable t) {
            COUNT_POST_APPLY.incrementAndGet();
            System.err.println("[NewFog] 插件 postApply 失败（忽略）: "
                    + delegate.getClass().getName() + "，" + mixinClassName + "，" + t);
        }
    }

    /**
     * 本实例包装的包名（诊断用）
     *
     * @return 包名；尚未 onLoad 时为空串
     */
    public String getMixinPackage() {
        return mixinPackage == null ? "" : mixinPackage;
    }
}
