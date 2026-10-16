package com.newfogl.loader.resolver;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * LoaderPrioritySorter - 加载器优先级排序
 *
 * 文档依据：03 号文档（mod加载器开发文档）8.5 节
 *
 * 职责：
 *   · 统计每个加载器的模组数量
 *   · 数量多者优先；数量相同时 Forge > NeoForge > Fabric
 *   · 输出一个 LoaderTag 列表，表示沙盒创建顺序
 *
 * 不负责：
 *   · 模组级别的排序（由 TopologicalSorter 负责）
 *   · 沙盒创建（由 SandboxPlanner 负责）
 *
 * 被依赖：
 *   · Main - 阶段5 加载器优先级
 *   · SandboxPlanner - 决定沙盒顺序
 */
public class LoaderPrioritySorter {

    /**
     * 按数量排序加载器
     *
     * @param mods 所有已解析的模组
     * @return 加载器列表，按优先级从高到低
     */
    public static List<LoaderTag> sort(List<ModDescriptor> mods) {
        // 1. 统计每个加载器的模组数量
        Map<LoaderTag, Integer> counts = new EnumMap<>(LoaderTag.class);
        for (LoaderTag tag : LoaderTag.values()) {
            counts.put(tag, 0);
        }
        for (ModDescriptor mod : mods) {
            LoaderTag tag = mod.getLoaderType();
            if (tag == LoaderTag.UNKNOWN) continue;
            counts.put(tag, counts.get(tag) + 1);
        }

        // 2. 生成初始列表（按固定顺序：FORGE, NEOFORGE, FABRIC）
        List<LoaderTag> result = new ArrayList<>();
        result.add(LoaderTag.FORGE);
        result.add(LoaderTag.NEOFORGE);
        result.add(LoaderTag.FABRIC);

        // 3. 按数量降序排序，数量相同时保持初始顺序
        //    Java 的 sort 是稳定排序，天然保持"数量相同"时的原始顺序
        result.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));

        return result;
    }

    /**
     * 获取某个加载器的模组数量
     * 供调用方做日志统计
     */
    public static Map<LoaderTag, Integer> countByLoader(List<ModDescriptor> mods) {
        Map<LoaderTag, Integer> counts = new EnumMap<>(LoaderTag.class);
        for (LoaderTag tag : LoaderTag.values()) {
            counts.put(tag, 0);
        }
        for (ModDescriptor mod : mods) {
            LoaderTag tag = mod.getLoaderType();
            if (tag == LoaderTag.UNKNOWN) continue;
            counts.put(tag, counts.get(tag) + 1);
        }
        return counts;
    }
}