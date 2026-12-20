package com.newfogl.loader.approval;

import com.newfogl.loader.preflight.FatalArbitrationError;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ConflictDetector - Mixin 修改点冲突裁决
 *
 * 文档依据：11 号文档 3.4 节（冲突检测）、6.4 节（红线 2：整条通过或拒绝）
 *
 * 职责：
 *   · 按"目标类 + 目标方法 + 注入类型 + 注入位置"给修改点分组
 *   · 把冲突分成致命 / 高危 / 安全三级
 *   · 致命冲突抛 FatalArbitrationError，拒绝启动并列出模组
 *   · 高危冲突输出织入顺序，供审批单与日志记录
 *
 * 不负责：
 *   · 读取类字节（由 MixinInjectionReader 负责）
 *   · 真正执行织入（由 Mixin 引擎负责）
 *
 * 分级口径（M06-010 修订，与实现行为一致）：
 *   · 致命：同一方法两个 @Overwrite；@Overwrite 与 @Inject/@Redirect 混用
 *   · 高危（WARNING，不拒绝启动）：
 *       - 同一注入点多个 @Redirect
 *       - 同一注入点多个 @Inject（方法体相同属功能重复，不同属逻辑叠加）
 *       - 同一注入点 @Inject 与 @Redirect 异构混用（M06-009 补判）
 *   · 安全：不同方法；同一方法不同注入点
 *
 * 历史说明：早期注释曾把"同注入点相同方法体的多个 @Inject"列为致命；
 * 实现按 WARNING 处理并保留至今——同一加载器房间内相同 body 是 Forge
 * 生态的合法共存（原生 Forge 按 priority 织入可跑），拒绝会误杀正常
 * 整合包，故修订注释为 WARNING 口径，不反过来提级。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ConflictDetector {

    /**
     * 冲突等级
     */
    public enum Severity {
        /** 直接拦截 */
        FATAL,
        /** 警告并记录织入顺序 */
        WARNING,
        /** 直接放行 */
        SAFE
    }

    /**
     * 一条冲突
     */
    public static final class Conflict {

        public final Severity severity;
        /** 修改点键 */
        public final String pointKey;
        /** 说明 */
        public final String message;
        /** 涉及的模组 */
        public final List<String> modIds;
        /** 织入顺序，按 priority 升序 */
        public final List<String> weaveOrder;

        Conflict(Severity severity, String pointKey, String message,
                 List<String> modIds, List<String> weaveOrder) {
            this.severity = severity;
            this.pointKey = pointKey;
            this.message = message;
            this.modIds = List.copyOf(modIds);
            this.weaveOrder = List.copyOf(weaveOrder);
        }

        /**
         * 单行描述
         *
         * @return 供日志使用的文本
         */
        public String describe() {
            return message + " @ " + pointKey + " ← " + String.join(", ", modIds)
                    + (weaveOrder.isEmpty() ? "" : "，织入顺序: "
                    + String.join(" → ", weaveOrder));
        }
    }

    /**
     * 裁决结果
     */
    public static final class Result {

        public final List<Conflict> fatal;
        public final List<Conflict> warnings;
        /** 安全共存的分组数，不逐条保留 */
        public final int safeGroups;

        Result(List<Conflict> fatal, List<Conflict> warnings, int safeGroups) {
            this.fatal = List.copyOf(fatal);
            this.warnings = List.copyOf(warnings);
            this.safeGroups = safeGroups;
        }

        public boolean hasFatal() {
            return !fatal.isEmpty();
        }
    }

    private ConflictDetector() {
    }

    /**
     * 裁决全部修改点
     *
     * @param injections 方法级修改点
     * @return 裁决结果
     */
    public static Result detect(List<MixinInjection> injections) {
        // 第一层按目标方法分组：@Overwrite 与 @Inject 的 kind/at 不同，
        // 只按注入点分组永远撞不到一起，会漏掉"混用"这种致命情况
        Map<String, List<MixinInjection>> byMethod = new LinkedHashMap<>();
        if (injections != null) {
            for (MixinInjection injection : injections) {
                if (injection == null) {
                    continue;
                }
                byMethod.computeIfAbsent(methodKey(injection),
                        key -> new ArrayList<>()).add(injection);
            }
        }

        List<Conflict> fatal = new ArrayList<>();
        List<Conflict> warnings = new ArrayList<>();
        int safeGroups = 0;

        for (Map.Entry<String, List<MixinInjection>> methodEntry : byMethod.entrySet()) {
            List<MixinInjection> methodGroup = methodEntry.getValue();
            Map<String, MixinInjection> byMod = firstByMod(methodGroup);
            if (byMod.size() < 2) {
                continue;
            }

            int overwrites = countKind(byMod.values(), "Overwrite");
            int others = countKind(byMod.values(), "Inject")
                    + countKind(byMod.values(), "Redirect");
            List<String> mods = new ArrayList<>(byMod.keySet());
            List<String> order = weaveOrder(byMod.values());

            // 致命 1：两个不同 @Overwrite（不看注入点，方法级就冲突）
            if (overwrites >= 2) {
                fatal.add(new Conflict(Severity.FATAL, methodEntry.getKey(),
                        "同一方法出现多个 @Overwrite", mods, order));
                continue;
            }
            // 致命 2：@Overwrite 与 @Inject/@Redirect 混用（同样方法级）
            if (overwrites > 0 && others > 0) {
                fatal.add(new Conflict(Severity.FATAL, methodEntry.getKey(),
                        "@Overwrite 与 @Inject/@Redirect 混用", mods, order));
                continue;
            }

            // 第二层按注入点分组：功能重复与织入顺序只在同一点上比较
            Map<String, List<MixinInjection>> byPoint = new LinkedHashMap<>();
            for (MixinInjection injection : methodGroup) {
                byPoint.computeIfAbsent(injection.pointKey(),
                        key -> new ArrayList<>()).add(injection);
            }

            for (Map.Entry<String, List<MixinInjection>> pointEntry : byPoint.entrySet()) {
                Map<String, MixinInjection> pointMods = firstByMod(pointEntry.getValue());
                if (pointMods.size() < 2) {
                    continue;
                }
                int injects = countKind(pointMods.values(), "Inject");
                int redirects = countKind(pointMods.values(), "Redirect");
                List<String> pointModIds = new ArrayList<>(pointMods.keySet());
                List<String> pointOrder = weaveOrder(pointMods.values());

                // 同注入点多个 @Inject 且方法体完全相同：同一加载器房间内的
                // 相同 body 是 Forge 生态的合法共存（原生 Forge 按 priority 织入可跑），
                // pointKey 已含 loader，跨加载器不会被分到同组。
                // 因此这只做提示（WARNING），绝不拒绝启动——拒绝会误杀正常整合包。
                if (injects >= 2 && sameInjectBody(pointMods.values())) {
                    warnings.add(new Conflict(Severity.WARNING, pointEntry.getKey(),
                            "多个模组在同一注入点写入相同逻辑（功能重复，Forge 内按 priority 共存）",
                            pointModIds, pointOrder));
                    continue;
                }
                // 高危：同一注入点多个 @Redirect
                if (redirects >= 2) {
                    warnings.add(new Conflict(Severity.WARNING, pointEntry.getKey(),
                            "同一注入点存在多个 @Redirect，按 priority 顺序织入",
                            pointModIds, pointOrder));
                    continue;
                }
                // M06-009 修复：同一注入点 @Inject 与 @Redirect 异构混用。
                // 旧实现只数 Inject≥2 / Redirect≥2，各一个时两个分支都不
                // 命中、直接记安全组——但 Redirect 改写调用语义、Inject 又
                // 在同点插入，互相覆盖/互斥，必须可见。与现有高危同级记
                // WARNING（织入结果由 priority 决定，不拒绝启动）
                if (injects > 0 && redirects > 0) {
                    warnings.add(new Conflict(Severity.WARNING, pointEntry.getKey(),
                            "同一注入点 @Inject 与 @Redirect 异构混用，按 priority 顺序织入",
                            pointModIds, pointOrder));
                    continue;
                }
                // 高危：同一注入点多个不同 @Inject
                if (injects >= 2) {
                    warnings.add(new Conflict(Severity.WARNING, pointEntry.getKey(),
                            "同一注入点存在多个不同 @Inject，按 priority 顺序织入",
                            pointModIds, pointOrder));
                    continue;
                }
                safeGroups++;
            }
        }

        return new Result(fatal, warnings, safeGroups);
    }

    /**
     * 方法级键：目标类 + 目标方法
     *
     * @param injection 修改点
     * @return 分组键
     */
    private static String methodKey(MixinInjection injection) {
        // 分组键必须带加载器：三加载器是隔离房间，同 loader 内多个 mod
        // 对同注入点写入相同逻辑是 Forge 生态的合法共存（原生 Forge 可跑），
        // 只有跨 loader 的修改才可能真正冲突，绝不能混在一起裁决
        return injection.loader + '|' + injection.targetClass + '#' + injection.targetMethod;
    }

    /**
     * 按模组去重，保留每个模组的第一条
     *
     * @param injections 修改点
     * @return modId → 修改点
     */
    private static Map<String, MixinInjection> firstByMod(List<MixinInjection> injections) {
        Map<String, MixinInjection> byMod = new LinkedHashMap<>();
        for (MixinInjection injection : injections) {
            byMod.putIfAbsent(injection.modId, injection);
        }
        return byMod;
    }

    /**
     * 统计某种注入类型的数量
     *
     * @param injections 修改点
     * @param kind       注入类型
     * @return 数量
     */
    private static int countKind(Collection<MixinInjection> injections, String kind) {
        int count = 0;
        for (MixinInjection injection : injections) {
            if (kind.equals(injection.kind)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 有致命冲突就拒绝启动
     *
     * @param result 裁决结果
     * @throws FatalArbitrationError 存在致命冲突
     */
    public static void enforce(Result result) {
        if (result == null || result.fatal.isEmpty()) {
            return;
        }

        StringBuilder detail = new StringBuilder();
        Set<String> mods = new LinkedHashSet<>();
        for (Conflict conflict : result.fatal) {
            detail.append("· ").append(conflict.describe()).append('\n');
            mods.addAll(conflict.modIds);
        }

        throw new FatalArbitrationError(
                "Mixin 冲突（功能重复）",
                "检测到无法共存的 Mixin 修改，已拒绝启动：\n" + detail,
                new ArrayList<>(mods));
    }

    /**
     * 判断同一注入点的多个 @Inject 方法体是否完全相同
     *
     * @param injections 组内修改
     * @return 至少两个 @Inject 且哈希全部相同返回 true
     */
    private static boolean sameInjectBody(Collection<MixinInjection> injections) {
        String first = null;
        int count = 0;
        for (MixinInjection injection : injections) {
            if (!"Inject".equals(injection.kind)) {
                continue;
            }
            count++;
            if (first == null) {
                first = injection.codeHash;
            } else if (!first.equals(injection.codeHash)) {
                return false;
            }
        }
        return count >= 2;
    }

    /**
     * 生成织入顺序
     *
     * @param injections 组内修改
     * @return 形如 modA(priority=1000) → modB(priority=1500)
     */
    private static List<String> weaveOrder(Collection<MixinInjection> injections) {
        List<MixinInjection> sorted = new ArrayList<>(injections);
        sorted.sort(Comparator.comparingInt((MixinInjection i) -> i.priority)
                .thenComparing(i -> i.modId));
        List<String> order = new ArrayList<>(sorted.size());
        for (MixinInjection injection : sorted) {
            order.add(injection.modId + "(priority=" + injection.priority + ')');
        }
        return order;
    }
}
