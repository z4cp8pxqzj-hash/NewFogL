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
 *   · 逐条裁决 Mixin 错误：目标通过审批的升级为 ERROR（让加载失败而不是半应用），
 *     不在通过列表里的一律 SKIP（属于被拒步骤，不该拖垮整个进程）
 *
 * 不负责：
 *   · 记录审批步骤（由 TransformStep 负责）
 *   · 决定回退哪个模组（运行期按模组捕获，后续接入）
 *
 * 依赖：
 *   · sponge-mixin 的 IMixinErrorHandler - 裁决接口
 *
 * 被依赖：
 *   · MixinEngine - 初始化时通过 Mixins.registerErrorHandlerClass 登记本类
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

    /**
     * 准备阶段失败
     *
     * 文档依据：11 号文档 3.3 节（解析不出来的目标直接拒绝该条请求）
     *
     * 逐条裁决：目标在审批通过列表里说明这条 mixin 本应生效，出错即真错误；
     * 不在列表里说明它属于被拒步骤，跳过而不是让整个进程失败。
     *
     * @param config    配置
     * @param throwable 原始异常
     * @param mixin     混入类
     * @param action    Mixin 的默认裁决
     * @return 通过目标一律 ERROR，其余 NONE（沿用 Mixin 原本裁决）
     */
    @Override
    public ErrorAction onPrepareError(IMixinConfig config, Throwable throwable,
                                      IMixinInfo mixin, ErrorAction action) {
        boolean fatal = isApproved(mixin);
        report(fatal ? "准备失败" : "准备跳过", config, mixin, throwable);
        return fatal ? ErrorAction.ERROR : ErrorAction.NONE;
    }

    /**
     * 应用阶段失败
     *
     * 文档依据：11 号文档 3.3 节（解析不出来的目标直接拒绝该条请求）
     *
     * @param targetClassName 目标类名
     * @param throwable       原始异常
     * @param mixin           混入类
     * @param action          Mixin 的默认裁决
     * @return 通过目标一律 ERROR，其余 NONE（沿用 Mixin 原本裁决）
     */
    @Override
    public ErrorAction onApplyError(String targetClassName, Throwable throwable,
                                    IMixinInfo mixin, ErrorAction action) {
        boolean fatal = MixinEngine.isApprovedTarget(targetClassName)
                || isApproved(mixin);
        report(fatal ? "应用失败" : "应用跳过",
                mixin == null ? null : mixin.getConfig(), mixin, throwable);
        return fatal ? ErrorAction.ERROR : ErrorAction.NONE;
    }

    /**
     * 混入类声明的目标类是否通过审批
     *
     * 审批名单登记的是目标类（11 号文档 3.3 节），不是混入类自己的名字；
     * 一条 mixin 可指向多个目标类，任一目标在通过列表里即按"本应生效"
     * 处理。旧实现用 getClassName() 匹配审批名单，目标名与混入类名
     * 几乎不可能相同，审批通过的 mixin 也会被判成被拒步骤。
     * getTargetClasses() 的存在以 sponge-mixin 0.17.5 javap 核对为准。
     *
     * @param mixin 混入类，可为空
     * @return 任一目标类通过审批返回 true
     */
    private static boolean isApproved(IMixinInfo mixin) {
        if (mixin == null) {
            return false;
        }
        for (String target : mixin.getTargetClasses()) {
            if (MixinEngine.isApprovedTarget(target)) {
                return true;
            }
        }
        return false;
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
