package com.newfogl.loader.sandbox;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SharedLibraryResolver - 共享库识别
 *
 * 文档依据：03 号文档（mod加载器开发文档）10.3 节
 *
 * 职责：
 *   · 统计每个被依赖的 mod 被哪些加载器依赖
 *   · 被 ≥2 个不同加载器依赖的 → 标记为共享库
 *   · 共享库应放在父加载器，让所有沙盒都能访问
 *
 * 不负责：
 *   · 实际创建类加载器（由游戏进程内的 ClassLoader 负责）
 *   · 把共享库从 mods 目录移出（由后续部署阶段处理）
 *
 * 局限：
 *   · 只识别 mods 文件夹里扫描到的库
 *   · 真正的共享库（Mixin、Architectury 核心）在 libraries 目录，不在扫描范围
 *
 * 被依赖：
 *   · SandboxPlanner - 标记共享库
 */
public class SharedLibraryResolver {

    /**
     * 识别结果
     */
    public static class Result {

        private final Set<String> sharedLibs;
        private final Map<String, Set<LoaderTag>> libToLoaders;

        public Result(Set<String> sharedLibs,
                      Map<String, Set<LoaderTag>> libToLoaders) {
            this.sharedLibs = sharedLibs;
            this.libToLoaders = libToLoaders;
        }

        /** 被多个加载器依赖的库 modId 集合 */
        public Set<String> getSharedLibs() {
            return sharedLibs;
        }

        /** 每个库被哪些加载器依赖 */
        public Map<String, Set<LoaderTag>> getLibToLoaders() {
            return libToLoaders;
        }
    }

    /**
     * 识别共享库
     *
     * @param mods 所有已解析的模组
     * @return 识别结果
     */
    public static Result resolve(List<ModDescriptor> mods) {
        // 1. 建立 modId → ModDescriptor 索引
        Map<String, ModDescriptor> byModId = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getModId() != null) {
                byModId.put(mod.getModId(), mod);
            }
        }

        // 2. 收集：每个被依赖的 modId，被哪些加载器依赖
        Map<String, Set<LoaderTag>> libToLoaders = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) continue;
            if (mod.getShortId() == null) continue;

            for (Dependency dep : mod.getHardDeps()) {
                String depId = dep.getModId();
                ModDescriptor depMod = byModId.get(depId);
                if (depMod == null) continue;
                if (depMod.getLoaderType() == LoaderTag.UNKNOWN) continue;

                libToLoaders
                        .computeIfAbsent(depId, k -> new HashSet<>())
                        .add(mod.getLoaderType());
            }
        }

        // 3. 被 ≥2 个不同加载器依赖的 → 共享库
        Set<String> sharedLibs = new HashSet<>();
        for (Map.Entry<String, Set<LoaderTag>> entry : libToLoaders.entrySet()) {
            if (entry.getValue().size() > 1) {
                sharedLibs.add(entry.getKey());
            }
        }

        return new Result(sharedLibs, libToLoaders);
    }
}