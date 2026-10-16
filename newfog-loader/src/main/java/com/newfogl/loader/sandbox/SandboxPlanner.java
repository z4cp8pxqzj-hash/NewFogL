package com.newfogl.loader.sandbox;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SandboxPlanner - 沙盒规划器
 *
 * 文档依据：03 号文档（mod加载器开发文档）10.1 节
 *
 * 职责：
 *   · 按加载器分组所有模组
 *   · 为每个加载器生成一个沙盒计划
 *   · 每个沙盒有独立的类加载器名称
 *
 * 不负责：
 *   · 实际的类加载（由游戏进程内的 ClassLoader 负责）
 *   · 共享库判定（由 SharedLibraryResolver 负责）
 *
 * 被依赖：
 *   · Main - 阶段8 沙盒规划
 */
public class SandboxPlanner {

    /**
     * 一个沙盒的计划
     */
    public static class SandboxPlan {

        private final LoaderTag loader;
        private final String classLoaderName;
        private final List<String> mods;
        private final List<String> sharedLibs;
        private final List<String> privateLibs;

        public SandboxPlan(LoaderTag loader,
                           String classLoaderName,
                           List<String> mods,
                           List<String> sharedLibs,
                           List<String> privateLibs) {
            this.loader = loader;
            this.classLoaderName = classLoaderName;
            this.mods = mods;
            this.sharedLibs = sharedLibs;
            this.privateLibs = privateLibs;
        }

        public LoaderTag getLoader() {
            return loader;
        }

        public String getClassLoaderName() {
            return classLoaderName;
        }

        public List<String> getMods() {
            return mods;
        }

        public List<String> getSharedLibs() {
            return sharedLibs;
        }

        public List<String> getPrivateLibs() {
            return privateLibs;
        }
    }

    /**
     * 规划沙盒
     *
     * @param mods 所有已解析的模组
     * @return 每个加载器一个沙盒计划
     */
    public static List<SandboxPlan> plan(List<ModDescriptor> mods) {
        Map<LoaderTag, List<String>> byLoader = new HashMap<>();

        for (ModDescriptor mod : mods) {
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) continue;
            if (mod.getShortId() == null) continue;

            byLoader
                    .computeIfAbsent(mod.getLoaderType(), k -> new ArrayList<>())
                    .add(mod.getShortId());
        }

        List<SandboxPlan> plans = new ArrayList<>();

        for (Map.Entry<LoaderTag, List<String>> entry : byLoader.entrySet()) {
            LoaderTag loader = entry.getKey();
            String classLoaderName = "NewFogSandboxClassLoader-"
                    + toCamelCase(loader.name()) + "-1";

            plans.add(new SandboxPlan(
                    loader,
                    classLoaderName,
                    entry.getValue(),
                    new ArrayList<>(),
                    new ArrayList<>()
            ));
        }

        return plans;
    }

    /**
     * FORGE → Forge
     * NEOFORGE → NeoForge
     * FABRIC → Fabric
     */
    private static String toCamelCase(String name) {
        switch (name) {
            case "FORGE":
                return "Forge";
            case "NEOFORGE":
                return "NeoForge";
            case "FABRIC":
                return "Fabric";
            default:
                String lower = name.toLowerCase();
                return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
        }
    }
}