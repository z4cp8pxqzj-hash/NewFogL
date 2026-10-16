package com.newfogl.loader.preflight;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.Dependency;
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
 * DependencyChecker - 红线3：依赖模糊拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 检查加载器归属不明的模组（UNKNOWN）
 *   · 检查硬依赖是否缺失
 *   · 检查硬依赖版本是否匹配
 *   · 检查软依赖是否缺失（缺失打 WARN，不拦）
 *   · 支持 jar-in-jar：捆绑的嵌套 mod 视为已提供
 *   · 跳过 Fabric API 子模块（fabric-* 前缀）
 *
 * 不负责：
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *
 * 被依赖：
 *   · PreFlightChecker - 六道红线第三道
 */
public class DependencyChecker {

    /**
     * 系统级依赖，不在 mods 文件夹里，跳过检查
     */
    private static final Set<String> SYSTEM_DEPS = new HashSet<>(Arrays.asList(
            "minecraft",
            "java",
            "forge",
            "neoforge",
            "fabricloader",
            "fabric-api",
            "fabric",
            "mcp"
    ));

    /**
     * 检查依赖是否完整
     *
     * @param mods   所有已解析的模组
     * @param logger 日志
     * @throws FatalArbitrationError 检测到硬依赖问题时抛出
     */
    public static void check(List<ModDescriptor> mods, NewFogLogger logger) {
        // 建立 modId → ModDescriptor 的索引
        Map<String, ModDescriptor> byModId = new HashMap<>();
        // 所有被 jar-in-jar 打包的 modId
        Set<String> bundledIds = new HashSet<>();

        for (ModDescriptor mod : mods) {
            byModId.put(mod.getModId(), mod);
            bundledIds.addAll(mod.getBundledModIds());
        }

        for (ModDescriptor mod : mods) {
            // 检查1：加载器归属不明
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) {
                List<String> affected = new ArrayList<>();
                affected.add(mod.getJarFileName());

                String message = "无法判定加载器归属: " + mod.getJarFileName();
                throw new FatalArbitrationError("DependencyMissing", message, affected);
            }

            // 检查2：硬依赖缺失 + 版本范围不匹配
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
                            + " 依赖 " + depId
                            + " 版本 " + dep.getVersionRange()
                            + "，但本地未找到";

                    throw new FatalArbitrationError("DependencyMissing", message, affected);
                }

                if (!versionMatches(depMod.getVersion(), dep.getVersionRange())) {
                    List<String> affected = new ArrayList<>();
                    affected.add(mod.getJarFileName());
                    affected.add(depMod.getJarFileName());

                    String message = "模组 " + mod.getModId()
                            + " 依赖 " + depId
                            + " 版本 " + dep.getVersionRange()
                            + "，但本地版本是 " + depMod.getVersion();

                    throw new FatalArbitrationError("DependencyMissing", message, affected);
                }
            }

            // 检查3：软依赖缺失 → WARN，不拦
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
                        + " 版本 " + dep.getVersionRange()
                        + " 未安装，若游戏崩溃可能与缺少该依赖有关");
            }
        }
    }

    /**
     * 判断某个依赖是否应该跳过检查
     *
     * 跳过规则：
     *   · 系统依赖
     *   · Fabric API 子模块（fabric- 前缀）
     *   · 当前 mod 自己捆绑的
     */
    private static boolean shouldSkip(String depId,
                                      ModDescriptor mod,
                                      Set<String> bundledIds) {
        if (SYSTEM_DEPS.contains(depId)) {
            return true;
        }
        if (depId.startsWith("fabric-")) {
            return true;
        }
        if (mod.getBundledModIds().contains(depId)) {
            return true;
        }
        return false;
    }

    /**
     * 判断版本是否匹配范围
     */
    private static boolean versionMatches(String version, String range) {
        if (range == null || range.isEmpty() || "*".equals(range.trim())) {
            return true;
        }
        if (version == null || version.isEmpty()) {
            return false;
        }

        version = stripSuffix(version.trim());
        range = decodeUnicode(range.trim());

        if (range.startsWith("[") || range.startsWith("(")) {
            return checkMavenRange(version, range);
        }
        return checkOperatorRange(version, range);
    }

    private static String stripSuffix(String version) {
        int plus = version.indexOf('+');
        if (plus > 0) {
            version = version.substring(0, plus);
        }
        int dash = version.indexOf('-');
        if (dash > 0) {
            version = version.substring(0, dash);
        }
        return version;
    }

    private static String decodeUnicode(String input) {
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
                    // 忽略，继续
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static int[] parseVersion(String version) {
        String[] parts = version.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                nums[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (NumberFormatException e) {
                nums[i] = 0;
            }
        }
        return nums;
    }

    private static int compareVersions(String v1, String v2) {
        int[] a = parseVersion(v1);
        int[] b = parseVersion(v2);
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int ai = i < a.length ? a[i] : 0;
            int bi = i < b.length ? b[i] : 0;
            if (ai != bi) {
                return Integer.compare(ai, bi);
            }
        }
        return 0;
    }

    private static boolean checkMavenRange(String version, String range) {
        boolean inclLow = range.startsWith("[");
        boolean inclHigh = range.endsWith("]");
        String inner = range.substring(1, range.length() - 1);
        int comma = inner.indexOf(',');

        if (comma < 0) {
            return compareVersions(version, inner.trim()) == 0;
        }

        String low = inner.substring(0, comma).trim();
        String high = inner.substring(comma + 1).trim();

        if (!low.isEmpty()) {
            int c = compareVersions(version, low);
            if (inclLow ? c < 0 : c <= 0) {
                return false;
            }
        }
        if (!high.isEmpty()) {
            int c = compareVersions(version, high);
            if (inclHigh ? c > 0 : c >= 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean checkOperatorRange(String version, String range) {
        String op;
        String target;

        if (range.startsWith(">=")) {
            op = ">=";
            target = range.substring(2).trim();
        } else if (range.startsWith("<=")) {
            op = "<=";
            target = range.substring(2).trim();
        } else if (range.startsWith(">")) {
            op = ">";
            target = range.substring(1).trim();
        } else if (range.startsWith("<")) {
            op = "<";
            target = range.substring(1).trim();
        } else if (range.startsWith("=")) {
            op = "=";
            target = range.substring(1).trim();
        } else {
            op = "=";
            target = range;
        }

        int c = compareVersions(version, target);
        switch (op) {
            case ">=":
                return c >= 0;
            case "<=":
                return c <= 0;
            case ">":
                return c > 0;
            case "<":
                return c < 0;
            case "=":
            default:
                return c == 0;
        }
    }
}