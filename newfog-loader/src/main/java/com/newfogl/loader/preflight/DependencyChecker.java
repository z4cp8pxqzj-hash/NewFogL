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
            byModId.put(mod.getModId(), mod);
            // 兼容别名：同 jar 提供多个 modId（如 polymorph_plus 提供 polymorph 别名），
            // 让依赖这些 alias 的模组能匹配到本描述符
            for (String alias : mod.getAliasModIds()) {
                byModId.put(alias, mod);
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
                            + " 版本 " + decodeUnicode(dep.getVersionRange())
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
                            + " 版本 " + decodeUnicode(dep.getVersionRange())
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
                        + " 版本 " + decodeUnicode(dep.getVersionRange())
                        + " 未安装，若游戏崩溃可能与缺少该依赖有关");
            }
        }
    }

    private static boolean shouldSkip(String depId,
                                      ModDescriptor mod,
                                      Set<String> bundledIds) {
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

    private static String decodeUnicode(String input) {
        if (input == null) return null;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '\\' && i + 5 < input.length() && input.charAt(i + 1) == 'u') {
                try {
                    int code = Integer.parseInt(input.substring(i + 2, i + 6), 16);
                    sb.append((char) code);
                    i += 6;
                    continue;
                } catch (NumberFormatException e) {
                    // 忽略
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }
}