package com.newfogl.loader.preflight;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MultiVersionChecker - 红线1：多版本拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.2 节
 *
 * 职责：
 *   · 检测同一加载器下，同 modid 是否出现多个版本
 *   · 触发时抛出 FatalArbitrationError
 *
 * 不负责：
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *   · 处理跨加载器重复（由 DuplicateChecker 负责）
 *
 * 判定规则：
 *   · 用 key = loaderType:modId 分组
 *   · 任何一组数量 > 1，判定为多版本冲突
 *
 * 被依赖：
 *   · PreFlightChecker - 六道红线第一道
 */
public class MultiVersionChecker {

    /**
     * 检查是否存在多版本冲突
     *
     * @param mods 所有已解析的模组
     * @throws FatalArbitrationError 检测到多版本冲突时抛出
     */
    public static void check(List<ModDescriptor> mods) {
        Map<String, List<ModDescriptor>> group = new HashMap<>();

        for (ModDescriptor mod : mods) {
            String key = mod.getLoaderType().name() + ":" + mod.getModId();
            group.computeIfAbsent(key, k -> new ArrayList<>()).add(mod);
        }

        for (Map.Entry<String, List<ModDescriptor>> entry : group.entrySet()) {
            List<ModDescriptor> sameModId = entry.getValue();
            if (sameModId.size() > 1) {
                List<String> affected = new ArrayList<>();
                for (ModDescriptor m : sameModId) {
                    affected.add(m.getJarFileName());
                }

                String modId = sameModId.get(0).getModId();
                String message = "模组 " + modId + " 存在多个版本: "
                        + String.join(", ", affected);

                throw new FatalArbitrationError("MultiVersion", message, affected);
            }
        }
    }
}