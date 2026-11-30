package com.newfogl.loader.mixin;

import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinErrorHandler;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * NewFogMixinErrorHandler - NewFog 对 Mixin 错误的裁决
 *
 * 文档依据：11 号文档 3.3 节（解析不出来的目标直接拒绝该条请求）、3.5 节（默认拒绝侧）
 *
 * 职责：
 *   · 把 Mixin 的注入/准备错误统一升级为 ERROR，让加载直接失败而不是半应用
 *
 * 不负责：
 *   · 记录审批步骤（由 TransformStep 负责）
 *   · 决定回退哪个模组（运行期按模组捕获，后续接入）
 *
 * 为什么需要：
 *   Mixin 默认对非必需配置只记 WARN 就继续，类会被"合并了一半"。
 *   NewFog 的规则是"要么整条生效，要么拒绝"，所以必须显式接管错误裁决。
 *
 * 注册方式：
 *   MixinEngine 初始化时调用 Mixins.registerErrorHandlerClass(本类名)，
 *   由 Mixin 反射实例化；不经过 ServiceLoader。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NewFogMixinErrorHandler implements IMixinErrorHandler {

    @Override
    public ErrorAction onPrepareError(IMixinConfig config, Throwable throwable,
                                      IMixinInfo mixin, ErrorAction action) {
        report("准备", config, mixin, throwable);
        return ErrorAction.ERROR;
    }

    @Override
    public ErrorAction onApplyError(String targetClassName, Throwable throwable,
                                    IMixinInfo mixin, ErrorAction action) {
        report("应用", mixin == null ? null : mixin.getConfig(), mixin, throwable);
        return ErrorAction.ERROR;
    }

    /**
     * 输出一条可定位的失败信息
     *
     * @param phase  阶段
     * @param config 配置
     * @param mixin  混入类
     * @param error  异常
     */
    private static void report(String phase, IMixinConfig config, IMixinInfo mixin,
                               Throwable error) {
        String configName = config == null ? "?" : config.getName();
        String mixinName = mixin == null ? "?" : mixin.getClassName();
        String message = error == null ? "" : error.toString();
        System.out.println("[NewFog] Mixin " + phase + "失败: " + configName
                + " / " + mixinName + "，" + message);
    }
}
