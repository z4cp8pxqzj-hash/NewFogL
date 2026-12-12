package com.newfogl.loader.approval;

/**
 * MixinInjection - 一条方法级 Mixin 修改
 *
 * 文档依据：11 号文档 3.3 节（转换请求）、3.4 节（冲突检测）
 *
 * 职责：
 *   · 表达"哪个模组、通过哪个混入类、对哪个目标方法、在什么位置、做了什么修改"
 *   · 携带注入方法规范化字节码的哈希，供 ConflictDetector 判断修改是否相同
 *
 * 不负责：
 *   · 读取 class（由 MixinInjectionReader 负责）
 *   · 冲突裁决（由 ConflictDetector 负责）
 *
 * 为什么要有 codeHash：
 *   · 只有"同一目标方法 + 同一注入位置 + 同一注入类型"还不够，
 *     两个模组可以在同一位置插入不同逻辑，那是共存而不是重复
 *   · 用户要求"修改是否相同"也纳入判定，所以对注入方法体做规范化哈希
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinInjection {

    /** 提出修改的模组 */
    public final String modId;
    /** 所属加载器 */
    public final String loader;
    /** 混入类内部名 */
    public final String mixinClass;
    /** 目标类内部名（已统一到 SRG 命名空间） */
    public final String targetClass;
    /** 目标方法，形如 method(Ldesc;)V；@Overwrite 用注入方法自身签名 */
    public final String targetMethod;
    /** 注入类型：Inject / Redirect / Overwrite / ModifyArg ... */
    public final String kind;
    /** 注入位置，例如 HEAD、RETURN、INVOKE:owner.name(desc)；Overwrite 固定 OVERWRITE */
    public final String at;
    /** 注入方法规范化字节码的 SHA-256 */
    public final String codeHash;
    /** @Mixin 的优先级，数值越小越先织入；默认 1000 */
    public final int priority;

    public MixinInjection(String modId, String loader, String mixinClass,
                          String targetClass, String targetMethod,
                          String kind, String at, String codeHash, int priority) {
        this.modId = modId == null ? "" : modId;
        this.loader = loader == null ? "" : loader;
        this.mixinClass = mixinClass == null ? "" : mixinClass;
        this.targetClass = targetClass == null ? "" : targetClass;
        this.targetMethod = targetMethod == null ? "" : targetMethod;
        this.kind = kind == null ? "" : kind;
        this.at = at == null ? "" : at;
        this.codeHash = codeHash == null ? "" : codeHash;
        this.priority = priority;
    }

    /**
     * 修改点键：目标类 + 目标方法 + 注入类型 + 注入位置
     *
     * @return 可直接用于分组的字符串
     */
    public String pointKey() {
        // 键带 loader：三加载器是隔离房间，跨 loader 的修改绝不共存，
        // 同 loader 内多 mod 对同点写入相同逻辑是 Forge 合法共存，不能混判
        return loader + '|' + targetClass + '#' + targetMethod + '#' + kind + '#' + at;
    }

    /**
     * 人类可读描述，冲突日志用
     *
     * @return 形如 modId(targetClass#targetMethod at=HEAD)
     */
    public String describe() {
        return modId + '(' + targetClass + '#' + targetMethod + " " + kind
                + " at=" + at + ", priority=" + priority + ')';
    }
}
