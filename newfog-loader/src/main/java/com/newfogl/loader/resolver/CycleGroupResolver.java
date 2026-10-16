package com.newfogl.loader.resolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CycleGroupResolver - 环组处理
 *
 * 文档依据：03 号文档（mod加载器开发文档）8.4 节
 *
 * 职责：
 *   · 接收 TarjanSCC 识别出的环组
 *   · 为每个环组分配编号（CG-001、CG-002 ...）
 *   · 环组内部按短编号字典序排序
 *   · 提供"节点 → 环组编号"的反查表
 *
 * 不负责：
 *   · 环组识别（由 TarjanSCC 负责）
 *   · 环组的实际加载（由沙盒和游戏进程负责）
 *
 * 处理规则：
 *   · 环组内部按短编号字典序初始化
 *   · 环组作为原子单元参与后续排序
 *   · 环组跨越加载器时，由调用方按模组数量决定归属
 *
 * 被依赖：
 *   · Main - 拓扑排序检测到环时调用
 */
public class CycleGroupResolver {

    /**
     * 一个环组
     */
    public static class CycleGroup {

        private final String groupId;
        private final List<String> nodes;

        public CycleGroup(String groupId, List<String> nodes) {
            this.groupId = groupId;
            this.nodes = nodes;
        }

        public String getGroupId() {
            return groupId;
        }

        public List<String> getNodes() {
            return nodes;
        }
    }

    /**
     * 处理结果
     */
    public static class Result {

        private final List<CycleGroup> groups;
        private final Map<String, String> nodeToGroup;

        public Result(List<CycleGroup> groups, Map<String, String> nodeToGroup) {
            this.groups = groups;
            this.nodeToGroup = nodeToGroup;
        }

        public List<CycleGroup> getGroups() {
            return groups;
        }

        /**
         * 查询某个节点属于哪个环组
         * 不属于任何环组返回 null
         */
        public String getGroupOf(String node) {
            return nodeToGroup.get(node);
        }
    }

    /**
     * 处理环组列表
     *
     * @param cycles TarjanSCC 的输出
     * @return 处理结果，含编号后的环组和反查表
     */
    public static Result resolve(List<List<String>> cycles) {
        List<CycleGroup> groups = new ArrayList<>();
        Map<String, String> nodeToGroup = new HashMap<>();

        if (cycles == null || cycles.isEmpty()) {
            return new Result(groups, nodeToGroup);
        }

        int counter = 1;
        for (List<String> cycle : cycles) {
            String groupId = String.format("CG-%03d", counter++);

            // 环组内部按短编号字典序排序
            List<String> sorted = new ArrayList<>(cycle);
            Collections.sort(sorted);

            CycleGroup group = new CycleGroup(groupId, sorted);
            groups.add(group);

            for (String node : sorted) {
                nodeToGroup.put(node, groupId);
            }
        }

        return new Result(groups, nodeToGroup);
    }
}