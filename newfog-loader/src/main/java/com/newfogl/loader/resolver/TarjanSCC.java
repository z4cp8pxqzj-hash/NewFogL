package com.newfogl.loader.resolver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;

/**
 * TarjanSCC - 强连通分量识别
 *
 * 文档依据：03 号文档（mod加载器开发文档）8.3 节
 *
 * 职责：
 *   · 用 Tarjan 算法识别依赖图中的环组（强连通分量）
 *   · 只返回 size > 1 的分量（真正的环）
 *
 * 不负责：
 *   · 处理环组（由 CycleGroupResolver 负责）
 *   · 拓扑排序（由 TopologicalSorter 负责）
 *
 * 算法：Tarjan
 *   · 为每个节点分配 index 和 lowlink
 *   · 用栈维护当前路径
 *   · lowlink == index 时，弹栈得到一个分量
 *   · 分量 size > 1 的即为环组
 *
 * 被依赖：
 *   · CycleGroupResolver - 拿到环组后处理
 */
public class TarjanSCC {

    private final DependencyGraph graph;

    private final Map<String, Integer> index;
    private final Map<String, Integer> lowlink;
    private final Set<String> onStack;
    private final Stack<String> stack;
    private final List<List<String>> components;

    private int currentIndex;

    public TarjanSCC(DependencyGraph graph) {
        this.graph = graph;
        this.index = new HashMap<>();
        this.lowlink = new HashMap<>();
        this.onStack = new HashSet<>();
        this.stack = new Stack<>();
        this.components = new ArrayList<>();
        this.currentIndex = 0;
    }

    /**
     * 找出所有环组（size > 1 的强连通分量）
     *
     * M03-008 修复：graph 为 null 时不再 NPE，按空图返回空环组列表
     *
     * @return 环组列表，每个环组是一个节点集合
     */
    public List<List<String>> findCycleGroups() {
        index.clear();
        lowlink.clear();
        onStack.clear();
        stack.clear();
        components.clear();
        currentIndex = 0;

        if (graph == null) {
            // 空图没有环组；调用方拿空列表走"无环"路径
            return new ArrayList<>();
        }

        for (String node : graph.getAllNodes()) {
            if (!index.containsKey(node)) {
                strongConnect(node);
            }
        }

        // 只保留 size > 1 的分量
        List<List<String>> cycles = new ArrayList<>();
        for (List<String> comp : components) {
            if (comp.size() > 1) {
                cycles.add(comp);
            }
        }
        return cycles;
    }

    /**
     * Tarjan 核心递归
     */
    private void strongConnect(String v) {
        index.put(v, currentIndex);
        lowlink.put(v, currentIndex);
        currentIndex++;
        stack.push(v);
        onStack.add(v);

        for (String w : graph.getSuccessors(v)) {
            if (!index.containsKey(w)) {
                strongConnect(w);
                lowlink.put(v, Math.min(lowlink.get(v), lowlink.get(w)));
            } else if (onStack.contains(w)) {
                lowlink.put(v, Math.min(lowlink.get(v), index.get(w)));
            }
        }

        if (lowlink.get(v).equals(index.get(v))) {
            // 找到一个强连通分量
            List<String> component = new ArrayList<>();
            String w;
            do {
                w = stack.pop();
                onStack.remove(w);
                component.add(w);
            } while (!w.equals(v));
            components.add(component);
        }
    }
}