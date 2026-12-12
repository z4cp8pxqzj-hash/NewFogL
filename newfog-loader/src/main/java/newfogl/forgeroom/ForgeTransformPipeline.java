package newfogl.forgeroom;

import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/**
 * ForgeTransformPipeline - 原版类定义前的官方变换件管线
 *
 * 文档依据：11 号文档 3.11 节、5.1.1 节（交付顺序第 2 项）
 *
 * 职责：
 *   · 在原版类 defineClass 之前，按官方顺序跑变换件：
 *     AccessTransformer → RuntimeDistCleaner → coremod → launch plugin
 *   · 审批已经校验过"基线字节"（共享父 findClass 里，审批在管线之前）；
 *     管线跑的是审批通过的字节，最后一步才是 Mixin（共享父负责），
 *     因此审批校验的是原始字节、Mixin 仍最后 —— 不违背审批铁律。
 *   · 用官方 ILaunchPluginService 接口驱动，与官方 TransformingClassLoader
 *     处理单个类的方式同源，不另写一套改造逻辑。
 *
 * 不负责：
 *   · 审批（RuntimeApprovalGate 是唯一强制点，见共享父 findClass）
 *   · Mixin（由 MixinEngine 在管线之后织入）
 *   · 变换件的收集（AT 表 / coremod 清单 / launch plugin 服务由官方 FML
 *     扫描阶段产生产物，见 3.11 节 completeScan 之后的收集；r5 接入）
 *
 * 说明：
 *   · 本类只引用官方 API 与 ASM，运行期需要 fmlloader / accesstransformers /
 *     coremods / modlauncher 等官方 jar 可见（lib-compile 提供编译期类路径）
 *   · 无变换件时管线原样返回，行为与未接入时一致
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class ForgeTransformPipeline {

    /** 加载器库是否参与变换（是否启用 Forge 官方化路径） */
    private final boolean enabled;

    /** 官方 launch plugin 服务，按 BEFORE / AFTER 相位分组 */
    private final Map<ILaunchPluginService.Phase, List<ILaunchPluginService>> launchPlugins;

    /** coremod 产物的 ITransformer 列表（官方 CoreModEngine.initializeCoreMods()）；可为空 */
    private List<cpw.mods.modlauncher.api.ITransformer<?>> coremodTransformers =
            java.util.List.of();

    /**
     * 空管线：什么都不做，等价于未接入
     */
    public ForgeTransformPipeline() {
        this(false, null);
    }

    /**
     * @param enabled      是否启用 Forge 官方化变换
     * @param launchPlugins 官方 launch plugin 服务（可为空）
     */
    public ForgeTransformPipeline(boolean enabled,
                                  List<ILaunchPluginService> launchPlugins) {
        this.enabled = enabled;
        this.launchPlugins = new EnumMap<>(ILaunchPluginService.Phase.class);
        if (launchPlugins != null) {
            for (ILaunchPluginService svc : launchPlugins) {
                if (svc == null) {
                    continue;
                }
                for (ILaunchPluginService.Phase phase :
                        svc.handlesClass(null, false)) {
                    this.launchPlugins
                            .computeIfAbsent(phase, k -> new ArrayList<>())
                            .add(svc);
                }
            }
        }
    }

    /**
     * 登记 coremod 产物（官方 coremods.CoreModEngine.initializeCoreMods() 的返回值）
     *
     * @param transformers coremod 产生的 ITransformer 列表；可为空
     */
    public void setCoremodTransformers(
            List<cpw.mods.modlauncher.api.ITransformer<?>> transformers) {
        this.coremodTransformers = transformers == null
                ? java.util.List.of()
                : java.util.List.copyOf(transformers);
    }

    /**
     * 是否启用
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 对原版类字节跑一遍官方变换件管线
     *
     * 调用方（共享父 findClass）保证：入参是审批通过的基线字节，
     * 返回结果继续交给 Mixin 织入。这里只跑 AT→DistCleaner→coremod→
     * launch plugin，不包含 Mixin。
     *
     * @param internalName 类内部名，如 net/minecraft/client/Main
     * @param data         基线字节
     * @return 变换后的字节；无变换件或未启用时原样返回
     */
    public byte[] transform(String internalName, byte[] data) {
        if (!enabled || data == null) {
            return data;
        }

        ClassReader reader = new ClassReader(data);
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.EXPAND_FRAMES);

        // 阶段一：launch plugin 的 BEFORE 相位（AccessTransformer 在此）
        runPhase(ILaunchPluginService.Phase.BEFORE, node, internalName);

        // 阶段二：coremod（官方 CoreModEngine.initializeCoreMods() 产物的改造）
        if (!coremodTransformers.isEmpty()) {
            runCoremod(node, internalName);
        }

        // 阶段三：launch plugin 的 AFTER 相位（RuntimeDistCleaner 在此）
        runPhase(ILaunchPluginService.Phase.AFTER, node, internalName);

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    /**
     * 跑一个相位的所有 launch plugin
     */
    private void runPhase(ILaunchPluginService.Phase phase,
                          ClassNode node, String internalName) {
        List<ILaunchPluginService> services = launchPlugins.get(phase);
        if (services == null || services.isEmpty()) {
            return;
        }
        org.objectweb.asm.Type type =
                org.objectweb.asm.Type.getObjectType(internalName);
        for (ILaunchPluginService svc : services) {
            try {
                svc.processClassWithFlags(phase, node, type, internalName);
            } catch (Throwable t) {
                // launch plugin 处理失败是内部接线问题（L4），不静默降级
                throw new IllegalStateException(
                        "Forge 变换件 " + svc.name() + " 处理失败: " + internalName, t);
            }
        }
    }

    /**
     * 跑 coremod 产物的 ITransformer 改造
     *
     * 与官方 TransformingClassLoader / TransformStore 处理单个类的方式一致：
     * 先按 Target 匹配到本类的 class / method / field 节点，再调用
     * transform(node, context) 就地改写。这里只处理目标类等于当前 internalName
     * 的变换器，跨类的（如 method_redirector）留待后续官方完整接入。
     */
    private void runCoremod(ClassNode node, String internalName) {
        String dotted = internalName.replace('/', '.');
        cpw.mods.modlauncher.api.ITransformerVotingContext voting =
                new VotingContext(dotted);

        for (cpw.mods.modlauncher.api.ITransformer<?> tx : coremodTransformers) {
            for (cpw.mods.modlauncher.api.ITransformer.Target target : tx.targets()) {
                if (target.getTargetType() == cpw.mods.modlauncher.api.ITransformer.TargetType.CLASS) {
                    if (!dotted.equals(target.getClassName())) {
                        continue;
                    }
                    applyTransformer(tx, node, voting, internalName);
                } else {
                    applyElementTransformer(tx, node, target, voting);
                }
            }
        }
    }

    /** 应用类级变换器 */
    @SuppressWarnings("unchecked")
    private void applyTransformer(cpw.mods.modlauncher.api.ITransformer<?> tx,
                                  ClassNode node,
                                  cpw.mods.modlauncher.api.ITransformerVotingContext voting,
                                  String internalName) {
        try {
            cpw.mods.modlauncher.api.ITransformer<ClassNode> t =
                    (cpw.mods.modlauncher.api.ITransformer<ClassNode>) tx;
            ClassNode out = t.transform(node, voting);
            // 就地改写：官方 TransformStore 允许变换器返回新节点或改原节点
            if (out != null && out != node) {
                node.name = out.name;
                node.access = out.access;
                node.superName = out.superName;
                node.interfaces = out.interfaces;
                node.fields = out.fields;
                node.methods = out.methods;
                node.visibleAnnotations = out.visibleAnnotations;
                node.invisibleAnnotations = out.invisibleAnnotations;
                node.signature = out.signature;
                node.version = out.version;
            }
        } catch (Throwable t) {
            throw new IllegalStateException(
                    "Forge coremod 类变换失败: " + internalName, t);
        }
    }

    /** 应用 method / field 级变换器（先按 Target 匹配节点，再调 transform） */
    @SuppressWarnings("unchecked")
    private void applyElementTransformer(cpw.mods.modlauncher.api.ITransformer<?> tx,
                                         ClassNode node,
                                         cpw.mods.modlauncher.api.ITransformer.Target target,
                                         cpw.mods.modlauncher.api.ITransformerVotingContext voting) {
        String dotted = target.getClassName().replace('/', '.');
        String className = node.name.replace('/', '.');
        if (!className.equals(dotted)) {
            return;
        }
        if (target.getTargetType() == cpw.mods.modlauncher.api.ITransformer.TargetType.METHOD) {
            for (org.objectweb.asm.tree.MethodNode mn : node.methods) {
                if (target.getElementName().equals(mn.name)
                        && (target.getElementDescriptor() == null
                        || target.getElementDescriptor().equals(mn.desc))) {
                    applyMethodTransformer(tx, mn, voting);
                }
            }
        } else if (target.getTargetType() == cpw.mods.modlauncher.api.ITransformer.TargetType.FIELD) {
            for (org.objectweb.asm.tree.FieldNode fn : node.fields) {
                if (target.getElementName().equals(fn.name)) {
                    applyFieldTransformer(tx, fn, voting);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void applyMethodTransformer(cpw.mods.modlauncher.api.ITransformer<?> tx,
                                        org.objectweb.asm.tree.MethodNode mn,
                                        cpw.mods.modlauncher.api.ITransformerVotingContext voting) {
        try {
            cpw.mods.modlauncher.api.ITransformer<org.objectweb.asm.tree.MethodNode> t =
                    (cpw.mods.modlauncher.api.ITransformer<org.objectweb.asm.tree.MethodNode>) tx;
            t.transform(mn, voting);
        } catch (Throwable th) {
            throw new IllegalStateException(
                    "Forge coremod 方法变换失败: " + mn.name + mn.desc, th);
        }
    }

    @SuppressWarnings("unchecked")
    private void applyFieldTransformer(cpw.mods.modlauncher.api.ITransformer<?> tx,
                                       org.objectweb.asm.tree.FieldNode fn,
                                       cpw.mods.modlauncher.api.ITransformerVotingContext voting) {
        try {
            cpw.mods.modlauncher.api.ITransformer<org.objectweb.asm.tree.FieldNode> t =
                    (cpw.mods.modlauncher.api.ITransformer<org.objectweb.asm.tree.FieldNode>) tx;
            t.transform(fn, voting);
        } catch (Throwable th) {
            throw new IllegalStateException(
                    "Forge coremod 字段变换失败: " + fn.name, th);
        }
    }

    /**
     * 最小化的投票上下文：审批已通过、字节已锁定，这里只按类名报告，
     * 谓词一律默认不命中（保守），审计活动为空。
     */
    private static final class VotingContext
            implements cpw.mods.modlauncher.api.ITransformerVotingContext {

        private final String className;

        VotingContext(String className) {
            this.className = className;
        }

        @Override
        public String getClassName() {
            return className;
        }

        @Override
        public boolean doesClassExist() {
            return true;
        }

        @Override
        public byte[] getInitialClassSha256() {
            return new byte[0];
        }

        @Override
        public java.util.List<cpw.mods.modlauncher.api.ITransformerActivity> getAuditActivities() {
            return java.util.List.of();
        }

        @Override
        public String getReason() {
            return "NewFogForgePipeline";
        }

        @Override
        public boolean applyFieldPredicate(
                cpw.mods.modlauncher.api.ITransformerVotingContext.FieldPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyMethodPredicate(
                cpw.mods.modlauncher.api.ITransformerVotingContext.MethodPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyClassPredicate(
                cpw.mods.modlauncher.api.ITransformerVotingContext.ClassPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyInstructionPredicate(
                cpw.mods.modlauncher.api.ITransformerVotingContext.InsnPredicate predicate) {
            return false;
        }
    }
}
