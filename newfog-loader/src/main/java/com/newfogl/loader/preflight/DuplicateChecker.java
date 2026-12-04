package com.newfogl.loader.preflight;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DuplicateChecker - 红线6：跨加载器重复拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.7 节
 *
 * 职责：
 *   · 检查同一 modid 是否出现在多个加载器中
 *   · 触发时抛出 FatalArbitrationError
 *
 * 不负责：
 *   · 同加载器下的多版本（由 MultiVersionChecker 负责）
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *
 * 判定规则：
 *   · 用 modId 分组，看每个 modId 对应几个加载器
 *   · 超过 1 个加载器 → 拦截
 *   · 核心库白名单跳过检查
 *
 * 被依赖：
 *   · PreFlightChecker - 六道红线第六道
 */
public class DuplicateChecker {

    /**
     * 核心库白名单，允许跨加载器存在
     */
    private static final Set<String> WHITELIST = new HashSet<>(Arrays.asList(
            "forge",
            "neoforge",
            "fabricloader",
            "fabric-api",
            "fabric",
            "minecraft",
            "java",
            "mcp",
            "mixin",
            "architectury",
            "cloth-config"
    ));

    /**
     * 检查是否存在跨加载器重复
     *
     * @param mods 所有已解析的模组
     * @throws FatalArbitrationError 检测到重复时抛出
     */
    public static void check(List<ModDescriptor> mods) {
        // 1. modId → 该 modId 出现过的加载器集合
        Map<String, Set<LoaderTag>> modIdToLoaders = new HashMap<>();
        // 2. modId → 该 modId 的所有模组（用于报告涉及文件）
        Map<String, List<ModDescriptor>> modIdToMods = new HashMap<>();

        for (ModDescriptor mod : mods) {
            String modId = mod.getModId();
            if (modId == null) continue;
            if (WHITELIST.contains(modId)) continue;
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) continue;

            modIdToLoaders
                    .computeIfAbsent(modId, k -> new HashSet<>())
                    .add(mod.getLoaderType());

            modIdToMods
                    .computeIfAbsent(modId, k -> new ArrayList<>())
                    .add(mod);
        }

        // 3. 检查每个 modId 是否出现在多个加载器中
        for (Map.Entry<String, Set<LoaderTag>> entry : modIdToLoaders.entrySet()) {
            if (entry.getValue().size() > 1) {
                String modId = entry.getKey();
                List<ModDescriptor> affectedMods = modIdToMods.get(modId);

                // 通用包：同一个 jar 声明了多套清单，会在多个加载器各建一份，
                // 这是设计支持的打包方式，不是"装了两份"
                if (sameJar(affectedMods)) {
                    continue;
                }

                List<String> affected = new ArrayList<>();
                for (ModDescriptor m : affectedMods) {
                    affected.add(m.getJarFileName());
                }

                String message = "模组 " + modId + " 同时存在于多个加载器中: "
                        + String.join(", ", affected);

                throw new FatalArbitrationError("CrossDuplicate", message, affected);
            }
        }
    }

    /**
     * 这些描述是否来自同一个 jar
     *
     * @param mods 同一 modId 的描述
     * @return 全部指向同一个文件返回 true
     */
    private static boolean sameJar(List<ModDescriptor> mods) {
        if (mods.isEmpty() || mods.get(0).getJarPath() == null) {
            return false;
        }
        java.nio.file.Path first = mods.get(0).getJarPath();
        for (ModDescriptor mod : mods) {
            if (mod.getJarPath() == null || !first.equals(mod.getJarPath())) {
                return false;
            }
        }
        return true;
    }
}