package com.newfogl.loader.preflight;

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
 *   · 支持 jar-in-jar：捆绑的嵌套 mod 视为已提供
 *   · 跳过 Fabric API 子模块（fabric-* 前缀）
 *   · 检测到时抛出 FatalArbitrationError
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
     * @param mods 所有已解析的模组
     * @throws FatalArbitrationError 检测到问题时抛出
     */
    public static void check(List<ModDescriptor> mods) {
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

                // 跳过系统依赖
                if (SYSTEM_DEPS.contains(depId)) {
                    continue;
                }

                // Fabric API 的子模块统一跳过
                // 例：fabric-rendering-data-attachment-v1、fabric-api-base
                if (depId.startsWith("fabric-")) {
                    continue;
                }

                // 跳过当前 mod 自己捆绑的依赖
                if (mod.getBundledModIds().contains(depId)) {
                    continue;
                }

                ModDescriptor depMod = byModId.get(depId);
                if (depMod == null) {
                    // 检查是否被其他 mod 捆绑提供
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

                // 版本范围不匹配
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
        }
    }

    /**
     * 判断版本是否匹配范围
     *
     * @param version 当前版本（如 "0.5.8"）
     * @param range   版本范围（如 ">=0.92.0" 或 "[47.0.0,)"）
     * @return 匹配返回 true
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

        // Maven 风格区间：[A,B] / [A,B) / (A,B] / (A,B) / [A,) / (,B]
        if (range.startsWith("[") || range.startsWith("(")) {
            return checkMavenRange(version, range);
        }

        // 操作符风格：>=A / >A / <=A / <A / =A / A
        return checkOperatorRange(version, range);
    }

    /**
     * 去掉版本号的后缀
     * 0.3.31+mc1.20.1 -> 0.3.31
     * 1.0.0-beta.1 -> 1.0.0
     */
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

    /**
     * 解码 unicode 转义
     * \u003e\u003d0.1 -> >=0.1
     */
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
                    // 解析失败，原样输出
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    /**
     * 把版本字符串拆成数字数组
     * "1.20.1" -> [1, 20, 1]
     */
    private static int[] parseVersion(String version) {
        String[] parts = version.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                // 只保留数字部分，"1a" -> "1"
                nums[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (NumberFormatException e) {
                nums[i] = 0;
            }
        }
        return nums;
    }

    /**
     * 比较两个版本号
     *
     * @return v1 > v2 返回正数，v1 < v2 返回负数，相等返回 0
     */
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

    /**
     * 检查 Maven 风格区间
     * [A,B] 闭区间、[A,B) 半开、[A,) 无上界
     */
    private static boolean checkMavenRange(String version, String range) {
        boolean inclLow = range.startsWith("[");
        boolean inclHigh = range.endsWith("]");
        String inner = range.substring(1, range.length() - 1);
        int comma = inner.indexOf(',');

        // 没逗号，视作精确匹配：[1.0.0]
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

    /**
     * 检查操作符风格
     * >=A / >A / <=A / <A / =A / A
     */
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
            // 没有操作符，视作精确匹配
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