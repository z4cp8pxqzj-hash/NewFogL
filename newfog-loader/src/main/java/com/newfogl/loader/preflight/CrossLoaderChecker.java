package com.newfogl.loader.preflight;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.scanner.ForbiddenCompatChecker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CrossLoaderChecker - 红线2：缝合怪拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.3 节
 *
 * 职责：
 *   · 调用 ForbiddenCompatChecker 检测每个模组是否用了兼容层
 *   · 按加载器归属检测"前置属于另一个加载器"的硬依赖
 *   · 检测到缝合怪时抛出 FatalArbitrationError
 *
 * 不负责：
 *   · 实际名称规则检测（由 ForbiddenCompatChecker 负责）
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *
 * 检测规则：
 *   · 依赖 sinytra_connector / forgified-fabric-api
 *   · Forge/NeoForge 模组依赖 Fabric API
 *   · Fabric 模组依赖 Forge / NeoForge
 *   · 任意加载器的硬依赖，其本地 jar 属于另一个加载器
 *     （例：Forge 模组的必装前置是本地已有的 Fabric 模组）
 *
 * 被依赖：
 *   · PreFlightChecker - 六道红线第二道
 */
public class CrossLoaderChecker {

    /**
     * 检查是否存在跨加载器缝合怪
     *
     * @param mods   所有已解析的模组
     * @param logger 日志器，用于软依赖的提示
     * @throws FatalArbitrationError 检测到缝合怪时抛出
     */
    public static void check(List<ModDescriptor> mods, NewFogLogger logger) {
        // 1. 名称规则：兼容层与已知 API 名称
        for (ModDescriptor mod : mods) {
            String reason = ForbiddenCompatChecker.check(mod);
            if (reason != null) {
                List<String> affected = new ArrayList<>();
                affected.add(mod.getJarFileName());

                String message = "模组 " + mod.getJarFileName()
                        + " 使用了跨加载器兼容层: " + reason;

                throw new FatalArbitrationError("CrossLoader", message, affected);
            }
        }

        // 2. 归属规则：硬依赖的本地 jar 是否属于另一个加载器
        Map<String, List<ModDescriptor>> byModId = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getModId() == null) continue;
            byModId.computeIfAbsent(mod.getModId(), k -> new ArrayList<>()).add(mod);
        }

        for (ModDescriptor mod : mods) {
            LoaderTag loader = mod.getLoaderType();
            if (loader == LoaderTag.UNKNOWN) continue;

            for (Dependency dep : mod.getHardDeps()) {
                ModDescriptor other = findOtherLoaderTarget(mod, dep.getModId(),
                        loader, byModId);
                if (other == null) continue;

                List<String> affected = new ArrayList<>();
                affected.add(mod.getJarFileName());
                affected.add(other.getJarFileName());

                String message = "模组 " + mod.getJarFileName()
                        + " 是 " + loader.getLabel()
                        + " 模组，但前置 " + dep.getModId()
                        + " 是 " + other.getLoaderType().getLabel()
                        + " 模组，无法跨加载器加载";

                throw new FatalArbitrationError("CrossLoader", message, affected);
            }

            // 软依赖跨加载器只提示，不拦截
            for (Dependency dep : mod.getSoftDeps()) {
                ModDescriptor other = findOtherLoaderTarget(mod, dep.getModId(),
                        loader, byModId);
                if (other == null || logger == null) continue;

                logger.warn(LogModule.PreFlight,
                        "模组 " + mod.getJarFileName()
                        + " 的可选前置 " + dep.getModId()
                        + " 属于 " + other.getLoaderType().getLabel()
                        + "，该可选功能不会生效");
            }
        }
    }

    /**
     * 查找某个依赖 id 在本地是否只有"另一个加载器"的版本
     *
     * @param mod     发起依赖的模组
     * @param depId   依赖的 modId
     * @param loader  发起依赖的模组所属加载器
     * @param byModId modId → 本地模组列表
     * @return 跨加载器目标；同加载器存在、对方归属未知或不存在时返回 null
     */
    private static ModDescriptor findOtherLoaderTarget(ModDescriptor mod,
                                                       String depId,
                                                       LoaderTag loader,
                                                       Map<String, List<ModDescriptor>> byModId) {
        if (depId == null || depId.isEmpty()) return null;
        if (mod.getBundledModIds().contains(depId)) return null;

        List<ModDescriptor> targets = byModId.get(depId);
        if (targets == null || targets.isEmpty()) return null;

        ModDescriptor firstOther = null;
        for (ModDescriptor target : targets) {
            LoaderTag targetLoader = target.getLoaderType();
            if (targetLoader == LoaderTag.UNKNOWN) continue;
            if (targetLoader == loader) return null;
            if (firstOther == null) firstOther = target;
        }
        return firstOther;
    }
}
