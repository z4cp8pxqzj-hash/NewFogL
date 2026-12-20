package com.newfogl.loader.preflight;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.version.VersionPredicate;
import com.newfogl.loader.version.VersionStyle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DependencyChecker - 红线3：依赖模糊拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 检查加载器归属不明的模组（UNKNOWN）
 *   · 检查硬依赖是否缺失
 *   · 检查硬依赖版本是否匹配（统一交给 VersionPredicate 判定）
 *   · 检查软依赖是否缺失（缺失打 WARN，不拦）
 *   · 支持 jar-in-jar：捆绑的嵌套 mod 视为已提供
 *   · 跳过 Fabric API 子模块（fabric-* 前缀）
 *
 * 不负责：
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 */
public class DependencyChecker {

    private static final Set<String> SYSTEM_DEPS = new HashSet<>(Arrays.asList(
            "minecraft", "java", "forge", "neoforge",
            "fabricloader", "fabric-api", "fabric", "mcp"
    ));

    public static void check(List<ModDescriptor> mods, NewFogLogger logger) {
        Map<String, ModDescriptor> byModId = new HashMap<>();
        Set<String> bundledIds = new HashSet<>();

        for (ModDescriptor mod : mods) {
            // M03-005 观测：key 冲突（同 modId 多描述符 / 别名与真实 modId
            // 撞车）时后者覆盖前者，版本校验可能取错描述符——冲突必须
            // 可见；主路径已被红线 1 / 红线 2 前置拦截，这里只留痕
            putById(byModId, mod.getModId(), mod, logger);
            // 兼容别名：同 jar 提供多个 modId（如 polymorph_plus 提供 polymorph 别名），
            // 让依赖这些 alias 的模组能匹配到本描述符
            for (String alias : mod.getAliasModIds()) {
                putById(byModId, alias, mod, logger);
            }
            bundledIds.addAll(mod.getBundledModIds());
        }

        for (ModDescriptor mod : mods) {
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) {
                List<String> affected = new ArrayList<>();
                affected.add(mod.getJarFileName());

                String message = "无法判定加载器归属: " + mod.getJarFileName();
                throw new FatalArbitrationError("DependencyMissing", message, affected);
            }

            // 硬依赖
            for (Dependency dep : mod.getHardDeps()) {
                String depId = dep.getModId();

                if (shouldSkip(depId, mod, bundledIds)) {
                    continue;
                }

                ModDescriptor depMod = byModId.get(depId);
                if (depMod == null) {
                    if (bundledIds.contains(depId)) {
                        continue;
                    }

                    List<String> affected = new ArrayList<>();
                    affected.add(mod.getJarFileName());

                    String message = "模组 " + mod.getModId()
                            + "（" + mod.getJarFileName() + "）"
                            + " 依赖 " + depId
                            + " 版本 " + com.newfogl.loader.util.UnicodeDecoder.decode(
                                    dep.getVersionRange())
                            + "，但本地未找到";

                    throw new FatalArbitrationError("DependencyMissing", message, affected);
                }

                if (!VersionPredicate.matches(depMod.getVersion(),
                        dep.getVersionRange(), versionStyle(mod))) {
                    List<String> affected = new ArrayList<>();
                    affected.add(mod.getJarFileName());
                    affected.add(depMod.getJarFileName());

                    String message = "模组 " + mod.getModId()
                            + "（" + mod.getJarFileName() + "）"
                            + " 依赖 " + depId
                            + " 版本 " + com.newfogl.loader.util.UnicodeDecoder.decode(
                                    dep.getVersionRange())
                            + "，但本地 " + depMod.getJarFileName()
                            + " 的版本是 " + depMod.getVersion();

                    throw new FatalArbitrationError("DependencyMissing", message, affected);
                }
            }

            // 软依赖 → WARN
            for (Dependency dep : mod.getSoftDeps()) {
                String depId = dep.getModId();

                if (shouldSkip(depId, mod, bundledIds)) {
                    continue;
                }
                if (byModId.containsKey(depId)) {
                    continue;
                }

                logger.warn(LogModule.PreFlight,
                        "模组 " + mod.getModId()
                        + " 的依赖 " + depId
                        + " 版本 " + com.newfogl.loader.util.UnicodeDecoder.decode(
                                dep.getVersionRange())
                        + " 未安装，若游戏崩溃可能与缺少该依赖有关");
            }
        }
    }

    /**
     * 以 modId / 别名登记描述符，key 已被其他描述符占用时 WARN 留痕
     *
     * M03-005 修复：byModId 后写覆盖前者时无任何痕迹，版本 / 依赖匹配
     * 可能取错描述符——冲突可见是排查别名遮蔽的最小要求
     */
    private static void putById(Map<String, ModDescriptor> byModId,
                                 String id, ModDescriptor mod, NewFogLogger logger) {
        if (id == null || id.isEmpty()) {
            return;
        }
        ModDescriptor previous = byModId.get(id);
        if (previous != null && previous != mod) {
            logger.warn(LogModule.PreFlight,
                    "依赖表键被覆盖: " + id + " 原 " + previous.getJarFileName()
                            + " ← 新 " + mod.getJarFileName());
        }
        byModId.put(id, mod);
    }

    private static boolean shouldSkip(String depId,
                                      ModDescriptor mod,
                                      Set<String> bundledIds) {
        // M03-004 修复：null / 空依赖 id 防空——上游一旦构造出 null modId
        // 不再以 NPE 形式把预检炸成"内部错误"
        if (depId == null || depId.isEmpty()) return true;
        if (SYSTEM_DEPS.contains(depId)) return true;
        if (depId.startsWith("fabric-")) return true;
        if (mod.getBundledModIds().contains(depId)) return true;
        return false;
    }

    /**
     * 按声明依赖的模组选择版本语义
     *
     * @param mod 声明依赖的模组
     * @return Fabric 语义或 Maven 语义
     *
     * 说明：
     *   · Fabric 的减号是预发布段，1.20.1-2.6.22 < 1.20.1
     *   · Forge / NeoForge 的减号是分隔符，1.20.1-47.2.0 > 1.20.1
     *   · 两者不能混用，否则修好一家会弄坏另一家
     */
    private static VersionStyle versionStyle(ModDescriptor mod) {
        return mod.getLoaderType() == LoaderTag.FABRIC
                ? VersionStyle.FABRIC
                : VersionStyle.MAVEN;
    }
}