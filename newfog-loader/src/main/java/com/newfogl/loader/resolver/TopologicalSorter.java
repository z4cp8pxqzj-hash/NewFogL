package com.newfogl.loader.resolver;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

/**
 * TopologicalSorter - 拓扑排序
 *
 * 文档依据：03 号文档（mod加载器开发文档）8.2 节
 *
 * 职责：
 *   · 用 Kahn 算法对依赖图做拓扑排序
 *   · 返回排序结果和"是否存在环"的标记
 *
 * 不负责：
 *   · 构建依赖图（由调用方负责）
 *   · 环组处理（由 TarjanSCC 和 CycleGroupResolver 负责）
 *
 * 算法：Kahn
 *   1. 计算所有节点入度
 *   2. 入度为 0 的节点入队
 *   3. 依次出队加入结果，邻居入度减 1
 *   4. 邻居入度变 0 时入队
 *   5. 重复直到队列为空
 *   6. 结果数量 < 节点总数 → 有环，交给 TarjanSCC
 *
 * 被依赖：
 *   · Main - 阶段4 依赖解析
 */
public class TopologicalSorter {

    /**
     * 排序结果
     */
    public static class Result {

        private final List<String> sorted;
        private final boolean hasCycle;

        public Result(List<String> sorted, boolean hasCycle) {
            this.sorted = sorted;
            this.hasCycle = hasCycle;
        }

        public List<String> getSorted() {
            return sorted;
        }

        public boolean hasCycle() {
            return hasCycle;
        }
    }

    /**
     * 执行拓扑排序
     *
     * M03-006 修复：就绪队列改为字典序优先队列——原先 LinkedList 队列
     * 的种子与入队顺序取自 HashMap / HashSet 遍历，同一份模组集合在
     * 不同进程下并列节点的先后可能漂移，加载顺序不可复现；
     * 按短编号字典序出队后结果稳定
     *
     * @param graph 依赖图
     * @return 排序结果（含"是否有环"标记）
     */
    public static Result sort(DependencyGraph graph) {
        List<String> result = new ArrayList<>();
        Queue<String> queue = new java.util.PriorityQueue<>();

        // 1. 所有入度为 0 的节点先入队
        for (String node : graph.getAllNodes()) {
            if (graph.getInDegree(node) == 0) {
                queue.offer(node);
            }
        }

        // 2. BFS 遍历
        while (!queue.isEmpty()) {
            String current = queue.poll();
            result.add(current);

            for (String next : graph.getSuccessors(current)) {
                graph.decreaseInDegree(next);
                if (graph.getInDegree(next) == 0) {
                    queue.offer(next);
                }
            }
        }

        // 3. 结果数量 < 节点总数 → 有环
        boolean hasCycle = result.size() != graph.size();
        return new Result(result, hasCycle);
    }
}