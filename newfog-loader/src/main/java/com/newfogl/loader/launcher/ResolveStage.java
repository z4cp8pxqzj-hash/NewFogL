package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.resolver.CycleGroupResolver;
import com.newfogl.loader.resolver.DependencyGraph;
import com.newfogl.loader.resolver.LoaderPrioritySorter;
import com.newfogl.loader.resolver.TarjanSCC;
import com.newfogl.loader.resolver.TopologicalSorter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ResolveStage - 阶段 4-5：依赖解析与加载器优先级
 *
 * 文档依据：03 号文档 8.1 ~ 8.5 节
 *
 * 职责：
 *   · 用硬依赖构建依赖图
 *   · 拓扑排序，检测环并做环组收敛
 *   · 统计并排序加载器优先级（仅日志展示）
 *
 * 不负责：
 *   · 预检（阶段 3）
 *   · 部署（阶段 8）
 */
public final class ResolveStage {

    private ResolveStage() {
    }

    /** 解析结果 */
    public static final class Result {
        /** 加载顺序（短编号列表） */
        public final List<String> loadOrder;
        /** 环组 */
        public final List<CycleGroupResolver.CycleGroup> cycleGroups;

        public Result(List<String> loadOrder,
                      List<CycleGroupResolver.CycleGroup> cycleGroups) {
            this.loadOrder = loadOrder;
            this.cycleGroups = cycleGroups;
        }
    }

    /** 依赖解析失败 */
    public static final class ResolveException extends Exception {
        public ResolveException(String message) {
            super(message);
        }
    }

    /**
     * 执行依赖解析
     *
     * @param context 加载器上下文
     * @param mods    扫描结果
     * @return 解析结果
     * @throws ResolveException 解析过程抛出异常
     */
    public static Result resolve(LoaderContext context, List<ModDescriptor> mods)
            throws ResolveException {
        try {
            DependencyGraph graph = buildGraph(mods, context);

            TopologicalSorter.Result sorted = TopologicalSorter.sort(graph);
            List<CycleGroupResolver.CycleGroup> groups = new ArrayList<>();

            if (sorted.hasCycle()) {
                context.logger.warn(LogModule.Resolver, "检测到循环依赖");
                TarjanSCC tarjan = new TarjanSCC(graph);
                List<List<String>> cycles = tarjan.findCycleGroups();
                groups = CycleGroupResolver.resolve(cycles).getGroups();
                context.logger.warn(LogModule.Resolver,
                        "发现 " + groups.size() + " 个环组");
            } else {
                context.logger.info(LogModule.Resolver,
                        "拓扑排序完成，共 " + sorted.getSorted().size() + " 个节点");
            }

            logPriority(context, mods);
            return new Result(sorted.getSorted(), groups);
        } catch (RuntimeException e) {
            throw new ResolveException("依赖解析异常: " + e.getMessage());
        }
    }

    /**
     * 构建依赖图
     *
     * 边方向：被依赖者 → 依赖者，保证被依赖的模组先加载
     */
    private static DependencyGraph buildGraph(List<ModDescriptor> mods,
                                              LoaderContext context) {
        DependencyGraph graph = new DependencyGraph();
        Map<String, String> idToShort = new HashMap<>();

        for (ModDescriptor mod : mods) {
            if (mod.getShortId() == null) {
                continue;
            }
            graph.addNode(mod.getShortId());
            if (mod.getModId() != null && !idToShort.containsKey(mod.getModId())) {
                idToShort.put(mod.getModId(), mod.getShortId());
            }
        }

        int missing = 0;
        for (ModDescriptor mod : mods) {
            if (mod.getShortId() == null || mod.getHardDeps() == null) {
                continue;
            }
            for (Dependency dep : mod.getHardDeps()) {
                if (dep == null || dep.getModId() == null) {
                    continue;
                }
                String target = idToShort.get(dep.getModId());
                if (target == null) {
                    ++missing;
                    context.logger.debug(LogModule.Resolver,
                            "硬依赖未在包内: " + dep.getModId());
                    continue;
                }
                graph.addEdge(target, mod.getShortId());
            }
        }

        context.logger.info(LogModule.Resolver,
                "依赖图构建完成，节点 " + mods.size() + "，外部硬依赖 " + missing);
        return graph;
    }

    /** 统计并记录加载器优先级（当前不参与启动顺序） */
    private static void logPriority(LoaderContext context, List<ModDescriptor> mods) {
        Map<LoaderTag, Integer> counts = LoaderPrioritySorter.countByLoader(mods);
        StringBuilder line = new StringBuilder();
        for (Map.Entry<LoaderTag, Integer> entry : counts.entrySet()) {
            if (line.length() > 0) {
                line.append(", ");
            }
            line.append(entry.getKey().name()).append('=').append(entry.getValue());
        }
        context.logger.info(LogModule.Resolver, "加载器统计: " + line);
        context.logger.info(LogModule.Resolver,
                "加载器优先级: " + LoaderPrioritySorter.sort(mods));
    }
}