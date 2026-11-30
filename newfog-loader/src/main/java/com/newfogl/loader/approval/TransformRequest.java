package com.newfogl.loader.approval;

import java.util.List;

/**
 * TransformRequest - 一条转换请求
 *
 * 文档依据：11 号文档 3.3 节（转换请求）
 *
 * 职责：
 *   · 把"某个模组要对某个目标做什么修改"表达成一条可裁决、可排序、可追溯的记录
 *
 * 不负责：
 *   · 修改本身的实现（Mixin 由 Mixin 执行器、coremod 由 coremod 执行器提供）
 *   · 冲突检测（由 ConflictDetector 负责）
 *
 * 字段说明：
 *   · targetClass   运行时命名空间（本项目统一为 SRG）的类内部名；空串表示没有可解析目标
 *   · targetMember  目标方法或字段，可为空；Mixin 在扫描阶段只解析到类
 *   · payload       配置路径或转换器类名，Mixin 为配置文件在 jar 内的路径
 *   · dependencies  依赖的其他请求编号，暂为空
 *   · reason        裁决原因，APPROVED 时为空串
 *
 * 为什么把 reason 放在请求里：
 *   文档 3.3 的字段表是"至少包含"，而 3.6 / 4.8 要求每条拒绝都能给出原因；
 *   把原因随请求一起返回，调用方不必再维护一张平行表。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class TransformRequest {

    /** 全局唯一编号 */
    public final String requestId;
    /** 提出请求的模组 */
    public final String modId;
    /** 所属加载器：fabric / forge / neoforge / newfog */
    public final String loader;
    /** 修改类型 */
    public final TransformKind kind;
    /** 目标类（运行时命名空间），空串表示没有可解析目标 */
    public final String targetClass;
    /** 目标方法或字段，可为空 */
    public final String targetMember;
    /** 配置来源，例如 mixins.json 文件名 */
    public final String source;
    /** 排序优先级，数值越小越先执行 */
    public final int priority;
    /** 配置路径或转换器类名 */
    public final String payload;
    /** 依赖的其他请求编号 */
    public final List<String> dependencies;
    /** 预检裁决 */
    public final TransformVerdict verdict;
    /** 裁决原因，APPROVED 时为空串 */
    public final String reason;

    public TransformRequest(String requestId, String modId, String loader,
                            TransformKind kind, String targetClass, String targetMember,
                            String source, int priority, String payload,
                            List<String> dependencies, TransformVerdict verdict,
                            String reason) {
        this.requestId = requestId == null ? "" : requestId;
        this.modId = modId == null ? "" : modId;
        this.loader = loader == null ? "" : loader;
        this.kind = kind == null ? TransformKind.MIXIN : kind;
        this.targetClass = targetClass == null ? "" : targetClass;
        this.targetMember = targetMember == null ? "" : targetMember;
        this.source = source == null ? "" : source;
        this.priority = priority;
        this.payload = payload == null ? "" : payload;
        this.dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        this.verdict = verdict == null ? TransformVerdict.UNVERIFIED : verdict;
        this.reason = reason == null ? "" : reason;
    }
}
