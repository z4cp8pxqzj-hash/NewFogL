package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.List;

/**
 * ForbiddenCompatChecker - 缝合怪检测器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.5 节
 *
 * 职责：
 *   · 检测模组是否使用了跨加载器兼容层
 *   · 返回检测原因，供上层决定如何处理
 *
 * 不负责：
 *   · 抛出异常（由 CrossLoaderChecker 负责）
 *   · 中止启动（由 PreFlightChecker 负责）
 *
 * 检测规则：
 *   · 依赖了 sinytra_connector 或 forgified-fabric-api
 *   · Forge/NeoForge 模组依赖了 Fabric API
 *   · Fabric 模组依赖了 Forge / NeoForge
 *
 * 被依赖：
 *   · CrossLoaderChecker - 预检红线2调用 check()
 */
public class ForbiddenCompatChecker {

    /**
     * 检查一个模组是否使用了跨加载器兼容层
     *
     * @param mod 已解析的模组
     * @return 通过返回 null，有问题返回具体原因
     */
    public static String check(ModDescriptor mod) {
        LoaderTag loader = mod.getLoaderType();

        // 合并硬依赖和软依赖，统一检查
        List<Dependency> allDeps = new ArrayList<>();
        allDeps.addAll(mod.getHardDeps());
        allDeps.addAll(mod.getSoftDeps());

        // 规则1：任何模组都不允许依赖跨加载器兼容层
        for (Dependency dep : allDeps) {
            String depId = dep.getModId();
            if ("sinytra_connector".equals(depId)
                    || "forgified-fabric-api".equals(depId)) {
                return "依赖了跨加载器兼容层: " + depId;
            }
        }

        // 规则2：Forge/NeoForge 模组不允许依赖 Fabric API
        if (loader == LoaderTag.FORGE || loader == LoaderTag.NEOFORGE) {
            for (Dependency dep : allDeps) {
                String depId = dep.getModId();
                if ("fabric-api".equals(depId)
                        || "fabric".equals(depId)
                        || "fabricloader".equals(depId)) {
                    return "Forge/NeoForge 模组依赖了 Fabric API: " + depId;
                }
            }
        }

        // 规则3：Fabric 模组不允许依赖 Forge / NeoForge
        if (loader == LoaderTag.FABRIC) {
            for (Dependency dep : allDeps) {
                String depId = dep.getModId();
                if ("forge".equals(depId) || "neoforge".equals(depId)) {
                    return "Fabric 模组依赖了 " + depId;
                }
            }
        }

        return null;
    }
}