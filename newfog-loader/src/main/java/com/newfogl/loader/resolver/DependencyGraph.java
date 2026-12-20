package com.newfogl.loader.resolver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DependencyGraph - 依赖图
 *
 * 文档依据：03 号文档（mod加载器开发文档）8.1 节
 *
 * 职责：
 *   · 存储模组之间的依赖关系
 *   · 提供入度、后继、节点的查询
 *   · 作为 TopologicalSorter 和 TarjanSCC 的输入
 *
 * 不负责：
 *   · 构建图（由调用方构建）
 *   · 拓扑排序（由 TopologicalSorter 负责）
 *   · 环检测（由 TarjanSCC 负责）
 *
 * 节点标识：短编号（如 "F-001"）
 * 边的方向：如果 A 依赖 B，则 B → A（B 必须先加载）
 *
 * 被依赖：
 *   · TopologicalSorter - 读取图做拓扑排序
 *   · TarjanSCC - 读取图做强连通分量分析
 */
public class DependencyGraph {

    /** 节点 → 后继节点集合 */
    private final Map<String, Set<String>> adjacency;

    /** 节点 → 入度 */
    private final Map<String, Integer> inDegree;

    public DependencyGraph() {
        this.adjacency = new HashMap<>();
        this.inDegree = new HashMap<>();
    }

    /**
     * 添加一个节点
     * 已存在则忽略
     */
    public void addNode(String node) {
        if (node == null) {
            return;
        }
        adjacency.computeIfAbsent(node, k -> new HashSet<>());
        inDegree.putIfAbsent(node, 0);
    }

    /**
     * 添加一条边：from → to
     *
     * 语义：from 必须在 to 之前加载
     * （调用方保证：from 是被依赖者，to 是依赖者）
     *
     * M03-001 修复：from == to 的自环边直接忽略——自环让节点入度
     * 恒为正，拓扑排序会把该节点判进环里，而 Tarjan 只返回 size>1
     * 的分量，自环节点最终既不在加载顺序也不在环组里被静默漏掉。
     * 模组硬依赖自身属元数据坏数据，忽略该边即可让节点正常入序
     */
    public void addEdge(String from, String to) {
        if (from == null || to == null) {
            return;
        }
        if (from.equals(to)) {
            // 自环：节点登记后不建边，也不累计入度
            addNode(from);
            return;
        }
        addNode(from);
        addNode(to);

        Set<String> successors = adjacency.get(from);
        if (successors.add(to)) {
            // 只有真正新增了边，才增加入度
            inDegree.put(to, inDegree.get(to) + 1);
        }
    }

    /**
     * 获取某个节点的所有后继
     */
    public Set<String> getSuccessors(String node) {
        Set<String> s = adjacency.get(node);
        return s == null ? new HashSet<>() : s;
    }

    /**
     * 获取所有节点
     */
    public Set<String> getAllNodes() {
        return adjacency.keySet();
    }

    /**
     * 获取某个节点的入度
     */
    public int getInDegree(String node) {
        return inDegree.getOrDefault(node, 0);
    }

    /**
     * 减少某个节点的入度（拓扑排序用）
     */
    public void decreaseInDegree(String node) {
        if (inDegree.containsKey(node)) {
            inDegree.put(node, inDegree.get(node) - 1);
        }
    }

    /**
     * 节点数量
     */
    public int size() {
        return adjacency.size();
    }

    /**
     * 是否存在某个节点
     */
    public boolean contains(String node) {
        return adjacency.containsKey(node);
    }

    /**
     * 所有入度为 0 的节点（拓扑排序起点）
     */
    public List<String> getZeroInDegreeNodes() {
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                result.add(entry.getKey());
            }
        }
        return result;
    }
}