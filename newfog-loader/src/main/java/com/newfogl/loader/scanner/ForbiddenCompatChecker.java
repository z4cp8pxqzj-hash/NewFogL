package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
 *   · 信雅互联（Sinytra Connector）写死拦截：模组自身、jiJ 内置、jar 内类、
 *     硬/软依赖，任意一种命中都拒绝，不提供开关
 *   · Forge/NeoForge 模组依赖了 Fabric API
 *   · Fabric 模组依赖了 Forge / NeoForge
 *
 * 被依赖：
 *   · CrossLoaderChecker - 预检红线2调用 check()
 */
public class ForbiddenCompatChecker {

    /**
     * 信雅互联（Sinytra Connector）相关的 modId
     *
     * 写死在这里，不读配置、不提供开关：Connector 与三加载器共存方案
     * 的类加载与命名空间前提直接冲突，允许它进来只会得到难以定位的崩溃。
     */
    private static final Set<String> CONNECTOR_IDS = Set.of(
            "sinytra_connector", "connector", "forgified-fabric-api");

    /** 文件名关键字：没有可解析清单时也能拦住 */
    private static final String[] CONNECTOR_FILE_MARKERS = {
            "sinytra", "forgified-fabric-api"
    };

    /** Connector 的类包前缀 */
    private static final String[] CONNECTOR_PACKAGES = {
            "org/sinytra/", "dev/sinytra/"
    };

    /**
     * 检查一个模组是否使用了跨加载器兼容层
     *
     * @param mod 已解析的模组
     * @return 通过返回 null，有问题返回具体原因
     */
    public static String check(ModDescriptor mod) {
        LoaderTag loader = mod.getLoaderType();

        // 规则0：信雅互联写死拦截。先看身份，再看依赖。
        String identity = checkConnectorIdentity(mod);
        if (identity != null) {
            return identity;
        }

        // 合并硬依赖和软依赖，统一检查
        List<Dependency> allDeps = new ArrayList<>();
        allDeps.addAll(mod.getHardDeps());
        allDeps.addAll(mod.getSoftDeps());

        // 规则1：任何模组都不允许依赖跨加载器兼容层
        for (Dependency dep : allDeps) {
            String depId = dep.getModId();
            if (depId != null && CONNECTOR_IDS.contains(depId.toLowerCase(Locale.ROOT))) {
                return "依赖了信雅互联（Sinytra Connector）: " + depId;
            }
        }

        // 规则2：Forge/NeoForge 模组不允许依赖 Fabric API
        if (loader == LoaderTag.FORGE || loader == LoaderTag.NEOFORGE) {
            for (Dependency dep : allDeps) {
                String depId = dep.getModId();
                // M02-010 修复：比较前大小写归一，与规则 1 口径一致，
                // 不规范打包的大写依赖 id 不再漏判
                String depKey = depId == null
                        ? "" : depId.toLowerCase(Locale.ROOT);
                if ("fabric-api".equals(depKey)
                        || "fabric".equals(depKey)
                        || "fabricloader".equals(depKey)) {
                    return "Forge/NeoForge 模组依赖了 Fabric API: " + depId;
                }
            }
        }

        // 规则3：Fabric 模组不允许依赖 Forge / NeoForge
        if (loader == LoaderTag.FABRIC) {
            for (Dependency dep : allDeps) {
                String depId = dep.getModId();
                // M02-010 修复：同规则 2，比较前大小写归一
                String depKey = depId == null
                        ? "" : depId.toLowerCase(Locale.ROOT);
                if ("forge".equals(depKey) || "neoforge".equals(depKey)) {
                    return "Fabric 模组依赖了 " + depId;
                }
            }
        }

        return null;
    }

    /**
     * 检查模组身份本身是不是信雅互联
     *
     * 覆盖四种写法：modId、文件名、jiJ 内置的 modId、jar 内的类包。
     * jar 打不开属于模组侧问题，交给扫描阶段计数，这里不误判。
     *
     * @param mod 已解析的模组
     * @return 命中返回原因；否则 null
     */
    private static String checkConnectorIdentity(ModDescriptor mod) {
        String modId = mod.getModId();
        if (modId != null && CONNECTOR_IDS.contains(modId.toLowerCase(Locale.ROOT))) {
            return "模组自身就是信雅互联（Sinytra Connector）: " + modId;
        }

        String fileName = mod.getJarFileName();
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            for (String marker : CONNECTOR_FILE_MARKERS) {
                if (lower.contains(marker)) {
                    return "文件名命中信雅互联（Sinytra Connector）: " + fileName;
                }
            }
        }

        for (String bundled : mod.getBundledModIds()) {
            if (bundled != null && CONNECTOR_IDS.contains(bundled.toLowerCase(Locale.ROOT))) {
                return "jiJ 内置了信雅互联（Sinytra Connector）: " + bundled;
            }
        }

        if (mod.getJarPath() != null) {
            try (ZipFile zip = new ZipFile(mod.getJarPath().toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    // 打包目录（META-INF/services、jars、jarjar、MANIFEST 等）
                    // 一律放行：它们只是资源与内嵌 jar，不是 Connector 的类；
                    // 内嵌 jar 里的内容由 ModDiscovery 当成独立模组处理
                    if (name.startsWith("META-INF/")) {
                        continue;
                    }
                    for (String prefix : CONNECTOR_PACKAGES) {
                        if (name.startsWith(prefix)) {
                            return "jar 内含信雅互联（Sinytra Connector）类: " + name;
                        }
                    }
                }
            } catch (IOException e) {
                // M02-011 修复：jar 打不开不再静默——留痕提示类包前缀
                // 检查被跳过，让降级可从日志对账（红线 2 的其他证据仍生效）
                System.err.println("[ForbiddenCompatChecker] 无法读取 jar，"
                        + "类包前缀检查跳过: " + mod.getJarPath()
                        + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            }
        }
        return null;
    }
}