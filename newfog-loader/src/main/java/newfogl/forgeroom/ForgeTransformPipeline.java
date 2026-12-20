package newfogl.forgeroom;

import cpw.mods.modlauncher.TransformStore;
import cpw.mods.modlauncher.TransformTargetLabel;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.api.ITransformerVotingContext;
import cpw.mods.modlauncher.api.TransformerVoteResult;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ForgeTransformPipeline - 原版类定义前的官方变换件管线
 *
 * 文档依据：11 号文档 3.11 节、5.1.1 节（交付顺序第 2 项）
 *
 * 职责：
 *   · 在共享父 defineClass 之前，按官方 ClassTransformer 的相位顺序跑
 *     官方变换件：launch plugin BEFORE 相位 → TransformStore 的
 *     ITransformer（AT / coremod 产物）→ launch plugin AFTER 相位
 *   · 审批已经校验过“基线字节”（共享父 findClass 里，审批在管线之前）；
 *     管线跑的是审批通过的字节，NewFog 的 Mixin 仍最后 —— 不违背审批铁律
 *
 * 运行宿主（关键约束，违反即 NoClassDefFoundError）：
 *   · 本类不由系统类加载器加载，而是由 ForgeRoomLoader 建的 BOOT 侧
 *     子加载器定义（URL 为 newfog-loader.jar、parent 为自建 BOOT 层的
 *     加载器）。因此本类可以直接 import 官方类型与 ASM：运行期它们
 *     全部解析到 BOOT 层的同一份定义，与官方 TransformingClassLoader
 *     处于同一类型空间，无两份类身份、无跨层 ClassCastException
 *   · 官方 TransformStore.getTransformersFor 是包私有方法（签名以
 *     modlauncher-10.0.9 javap 核对为准），本类经构造期缓存的 Method
 *     句柄调用；BOOT 层所有包已 open，setAccessible 可行
 *
 * 不负责：
 *   · 审批（RuntimeApprovalGate 是共享父 findClass 里唯一的强制点）
 *   · Mixin：官方 Mixin transformation service 的 ITransformer 与名为
 *     mixin 的 launch plugin 一律跳过 —— 一条运行链只有 NewFog 的
 *     MixinEngine 一个内核（红线 2；11 号文档 2.7 节）；跳过计数并
 *     打印样例（11 号文档 11.1 第 4 条口径）
 *   · 变换件的收集：TransformStore 与 LaunchPluginHandler 由官方扫描
 *     链产出，由 ForgeRoomLoader 反射接线（11 号文档 3.11 节）
 *
 * 说明：
 *   · 无变换件命中时管线原样返回字节，行为与未接入时一致
 *   · TransformStore 变换件按官方 ClassTransformer.transform 的顺序执行
 *     （modlauncher-10.0.9 反汇编核对）：字段级 → 方法级 → 类级
 *     （LabelType.CLASS 最后），方法 / 字段级投票后整表替换回节点
 *   · 每级变换件先经官方 performVote 语义投票（反汇编核对）：
 *     REJECT → 立即上抛、NO → 本轮移除、YES → 应用第一个后重新投票、
 *     仅剩 DEFER → 死锁上抛；不复用官方包私有的
 *     VoteRejectedException / VoteDeadlockException，以
 *     IllegalStateException 等价上抛（L4，不吞不降级）
 *   · 投票通过后的官方 auditTrail 记录不在本管线内重建，口径由产品
 *     另行决定（不擅自定）
 *   · launch plugin 的 reason 参数按官方口径传 "classloading"（共享父
 *     defineClass 场景）；processClassWithFlags 的 int 返回值未解释：
 *     官方语义在 LaunchPluginHandler 内部消费，此处透传不处理
 *     （未验证项，dry-run 后对照官方行为再定，不在本次范围内猜测）
 *   · LabelType.PRE_CLASS 不在本管线查询范围：官方使用语义未经核对，
 *     留待 dry-run 观察（不猜）
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class ForgeTransformPipeline {

    private static final String PREFIX = "[NewFog/Forge] ";

    /** 官方 reason 口径：共享父 defineClass 场景对应官方 classloading（反汇编核对） */
    private static final String REASON = "classloading";

    private final TransformStore store;

    /** 官方 launch plugin（已排除 Mixin）；相位按官方语义逐类查询 */
    private final List<ILaunchPluginService> launchPlugins = new ArrayList<>();

    /** getTransformersFor(String, LabelType) 的反射句柄（包私有） */
    private final Method classTransformerQuery;
    /** getTransformersFor(String, MethodNode) 的反射句柄（包私有） */
    private final Method methodTransformerQuery;
    /** getTransformersFor(String, FieldNode) 的反射句柄（包私有） */
    private final Method fieldTransformerQuery;

    /** 跳过的官方 Mixin 变换器总次数（同一变换器命中多个类会累计） */
    private int skippedMixinTransformers;
    /** 已打印过跳过样例的变换器类型（每个类型只打一条样例，避免刷屏） */
    private final Set<String> mixinSkipReported = new HashSet<>();

    /**
     * @param store   官方 TransformStore（AT / coremod 变换件已登记）
     * @param plugins 官方 LaunchPluginHandler 收集的全部 launch plugin
     */
    public ForgeTransformPipeline(TransformStore store, List<ILaunchPluginService> plugins) {
        this.store = store;
        this.classTransformerQuery = queryMethod("类级", TransformTargetLabel.LabelType.class);
        this.methodTransformerQuery = queryMethod("方法级", MethodNode.class);
        this.fieldTransformerQuery = queryMethod("字段级", FieldNode.class);
        int excluded = 0;
        if (plugins != null) {
            for (ILaunchPluginService svc : plugins) {
                if (svc == null) {
                    continue;
                }
                if ("mixin".equals(svc.name())) {
                    excluded++;
                    continue;
                }
                launchPlugins.add(svc);
            }
        }
        System.out.println(PREFIX + "变换件管线收集 launch plugin "
                + launchPlugins.size() + " 个，排除官方 Mixin plugin "
                + excluded + " 个（NewFog MixinEngine 是唯一内核）");
    }

    /**
     * 对原版类字节跑一遍官方变换件管线
     *
     * 调用方（共享父 findClass）保证：入参是审批通过的基线字节，
     * 返回结果继续交给 NewFog 的 Mixin 织入，Mixin 始终最后。
     *
     * @param internalName 类内部名，如 net/minecraft/client/Main
     * @param data         基线字节
     * @return 变换后的字节；无变换件命中时原样返回
     */
    public byte[] transform(String internalName, byte[] data) {
        if (data == null) {
            return data;
        }
        ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, ClassReader.EXPAND_FRAMES);
        String className = internalName.replace('/', '.');
        Type type = Type.getObjectType(internalName);

        // 阶段一：launch plugin 的 BEFORE 相位（DistCleaner 在此）
        runLaunchPlugins(ILaunchPluginService.Phase.BEFORE, node, type, className);

        // 阶段二：TransformStore 的 ITransformer（AT / coremod 产物）
        runTransformers(node, className);

        // 阶段三：launch plugin 的 AFTER 相位
        runLaunchPlugins(ILaunchPluginService.Phase.AFTER, node, type, className);

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    /**
     * 跑一个相位的 launch plugin
     *
     * 相位归属按官方语义逐类查询（handlesClass），不做构造期静态分组：
     * 官方 TransformPluginHandler 也是按类查询相位；旧版构造期
     * handlesClass(null, false) 的分组方式不是官方语义，已废弃。
     * reason 参数按官方口径传 classloading（第三个参数是 reason，
     * 不是类名；官方 ClassTransformer 传 "classloading" / "computing_frames"）。
     */
    private void runLaunchPlugins(ILaunchPluginService.Phase phase,
                                  ClassNode node, Type type, String className) {
        for (ILaunchPluginService svc : launchPlugins) {
            EnumSet<ILaunchPluginService.Phase> phases =
                    svc.handlesClass(type, false, REASON);
            if (phases == null || !phases.contains(phase)) {
                continue;
            }
            try {
                svc.processClassWithFlags(phase, node, type, REASON);
            } catch (Throwable t) {
                // 已通过审批的字节在官方变换件上失败，属接线问题（L4），不降级
                throw new IllegalStateException(
                        "Forge 变换件 " + svc.name() + " 处理失败: " + className, t);
            }
        }
    }

    /**
     * 跑 TransformStore 里命中本类的 ITransformer（AT / coremod 产物）
     *
     * 官方 ClassTransformer.transform 的顺序与语义（modlauncher-10.0.9
     * 反汇编核对）：字段级 → 方法级 → 类级（LabelType.CLASS 最后）；
     * 方法 / 字段级逐节点投票后整表替换回节点；与官方的唯一差异是
     * 官方 Mixin 的变换器被跳过（唯一内核红线），其余全量转发。
     * PRE_CLASS 官方语义未核对，不查询（不猜）。
     */
    @SuppressWarnings("unchecked")
    private void runTransformers(ClassNode node, String className) {
        ITransformerVotingContext context = new VotingContext(className);

        // 字段级：逐字段查询投票，官方整表替换 node.fields
        List<FieldNode> fieldsOut = new ArrayList<>(node.fields.size());
        for (FieldNode fn : node.fields) {
            String where = className + " 字段 " + fn.name;
            List<ITransformer<FieldNode>> fieldTxs =
                    filterMixin(query(fieldTransformerQuery, className, fn), where);
            fieldsOut.add(fieldTxs.isEmpty()
                    ? fn : performVote(fieldTxs, fn, context, where));
        }
        node.fields = fieldsOut;

        // 方法级：逐方法查询投票，官方整表替换 node.methods
        List<MethodNode> methodsOut = new ArrayList<>(node.methods.size());
        for (MethodNode mn : node.methods) {
            String where = className + " 方法 " + mn.name + mn.desc;
            List<ITransformer<MethodNode>> methodTxs =
                    filterMixin(query(methodTransformerQuery, className, mn), where);
            methodsOut.add(methodTxs.isEmpty()
                    ? mn : performVote(methodTxs, mn, context, where));
        }
        node.methods = methodsOut;

        // 类级（官方顺序最后）：LabelType.CLASS 查询入口
        List<ITransformer<ClassNode>> classTxs =
                filterMixin(query(classTransformerQuery, className,
                        TransformTargetLabel.LabelType.CLASS), className);
        if (!classTxs.isEmpty()) {
            ClassNode out = performVote(classTxs, node, context, className);
            // 官方允许变换器返回新节点或就地改写（TransformStore 语义）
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
        }
    }

    /**
     * 复制官方变换件列表并跳过官方 Mixin 的变换器
     *
     * 复制是必须的：投票要移除票值为 NO / 已应用的变换器，直接在
     * getTransformersFor 的返回列表上移除会改写官方 TransformStore
     * 的内部登记（官方 ClassTransformer 也是先包一层 ArrayList）。
     */
    @SuppressWarnings("unchecked")
    private <T> List<ITransformer<T>> filterMixin(List<?> raw, String where) {
        List<ITransformer<T>> out = new ArrayList<>();
        for (Object o : raw) {
            ITransformer<T> tx = (ITransformer<T>) o;
            if (!skipOfficialMixin(tx, where)) {
                out.add(tx);
            }
        }
        return out;
    }

    /**
     * 官方 performVote 语义（ClassTransformer 反汇编核对）
     *
     * 每轮按 castVote 分组：REJECT → 立即上抛；NO → 本轮移除；
     * YES → 应用第一个后移除并重新投票；仅剩 DEFER → 死锁上抛。
     * 不复用官方包私有的 VoteRejectedException / VoteDeadlockException，
     * 以 IllegalStateException 等价上抛（L4）：不吞、不降级、不猜。
     * 投票通过后的官方 auditTrail 记录不在本管线内重建（口径由产品决定）。
     *
     * @param transformers 本轮候选（会被本方法修改；调用方须传复制副本）
     * @param node        目标节点（类 / 方法 / 字段）
     * @param context     投票上下文
     * @param where       定位描述，用于异常消息
     * @return 投票后（可能被替换的）节点
     */
    private <T> T performVote(List<ITransformer<T>> transformers, T node,
                              ITransformerVotingContext context, String where) {
        while (!transformers.isEmpty()) {
            Map<TransformerVoteResult, List<ITransformer<T>>> votes =
                    new EnumMap<>(TransformerVoteResult.class);
            for (ITransformer<T> tx : transformers) {
                votes.computeIfAbsent(tx.castVote(context), k -> new ArrayList<>()).add(tx);
            }
            List<ITransformer<T>> rejected = votes.get(TransformerVoteResult.REJECT);
            if (rejected != null) {
                throw new IllegalStateException("Forge 官方变换件投票否决: " + where
                        + "，否决方 " + names(rejected));
            }
            List<ITransformer<T>> noVotes = votes.get(TransformerVoteResult.NO);
            if (noVotes != null) {
                transformers.removeAll(noVotes);
            }
            if (transformers.isEmpty()) {
                break;
            }
            List<ITransformer<T>> yes = votes.get(TransformerVoteResult.YES);
            if (yes != null && !yes.isEmpty()) {
                ITransformer<T> tx = yes.get(0);
                try {
                    node = tx.transform(node, context);
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "Forge 变换件改造失败（投票通过后）: " + where, t);
                }
                transformers.remove(tx);
                continue;
            }
            // 无 REJECT / NO / YES 且非空，剩下的只能是 DEFER：官方按死锁上抛
            throw new IllegalStateException("Forge 官方变换件投票死锁（仅剩 DEFER）: "
                    + where + "，参与方 " + names(transformers));
        }
        return node;
    }

    /** 变换器实现类名清单（异常消息用） */
    private static String names(List<? extends ITransformer<?>> transformers) {
        StringBuilder sb = new StringBuilder();
        for (ITransformer<?> tx : transformers) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(tx.getClass().getName());
        }
        return sb.toString();
    }

    /**
     * 官方 Mixin 的 ITransformer 跳过判断
     *
     * 双口径：模块名或类名含 "Mixin"/"mixin"（sponge-mixin 的自动模块名
     * 与官方 Mixin 服务的实现类名均命中）。误伤面为零：AT / DistCleaner /
     * coremod 的实现类与模块名都不含该字样（1.20.1 名单已核对：
     * fmlloader 只注册 SLF4JFixerLaunchPluginService 一个 launch plugin）。
     * 命中计数，每类型打一条样例。
     */
    private boolean skipOfficialMixin(ITransformer<?> tx, String where) {
        String module = tx.getClass().getModule().getName();
        boolean mixin = (module != null && module.contains("mixin"))
                || tx.getClass().getName().contains("Mixin");
        if (!mixin) {
            return false;
        }
        skippedMixinTransformers++;
        if (mixinSkipReported.add(tx.getClass().getName())) {
            System.out.println(PREFIX + "跳过官方 Mixin 变换器 "
                    + tx.getClass().getName() + "（模块 " + module
                    + "，首见目标 " + where + "；NewFog MixinEngine 是唯一内核）");
        }
        return true;
    }

    /**
     * 经缓存句柄查询 TransformStore 的变换件列表
     *
     * getTransformersFor 为纯查询、无副作用（javap 反汇编核对）。
     * 失败按 L4 上抛，保留完整异常链。
     */
    private List<?> query(Method queryMethod, Object... args) {
        try {
            return (List<?>) queryMethod.invoke(store, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("官方 TransformStore 变换件查询失败", cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("官方 TransformStore 变换件查询调用失败", e);
        }
    }

    /**
     * 缓存 getTransformersFor 的反射句柄（构造期一次性完成，失败即 L4）
     */
    private static Method queryMethod(String describe, Class<?> nodeType) {
        try {
            Method m = TransformStore.class.getDeclaredMethod(
                    "getTransformersFor", String.class, nodeType);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(
                    "官方 TransformStore 缺少变换件查询入口: " + describe, e);
        }
    }

    /**
     * 最小化的投票上下文：审批已通过、字节已锁定，这里只按类名报告，
     * 谓词一律默认不命中（保守），审计活动为空；reason 与官方一致传
     * classloading（官方 VotingContext 的 reason 即 transform 调用原因，
     * ClassTransformer 反汇编核对）。
     */
    private static final class VotingContext implements ITransformerVotingContext {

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
        public List<ITransformerActivity> getAuditActivities() {
            return List.of();
        }

        @Override
        public String getReason() {
            return REASON;
        }

        @Override
        public boolean applyFieldPredicate(ITransformerVotingContext.FieldPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyMethodPredicate(ITransformerVotingContext.MethodPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyClassPredicate(ITransformerVotingContext.ClassPredicate predicate) {
            return false;
        }

        @Override
        public boolean applyInstructionPredicate(ITransformerVotingContext.InsnPredicate predicate) {
            return false;
        }
    }
}
