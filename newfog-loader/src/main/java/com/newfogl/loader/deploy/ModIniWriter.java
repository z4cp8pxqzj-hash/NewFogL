package com.newfogl.loader.deploy;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ModIniWriter - mod.ini 纯表单写入器
 *
 * 文档依据：02 号接口文档、03 号 mod 加载器开发文档（设计文档相关章节）
 *
 * 职责：
 *   · 以"打开 mod 所在位置"文件夹（源目录 mods/{实例}/mods）里的 mod 为准，
 *     把"短编号 ↔ 真实 mod 文件"的对应关系落成纯表单
 *   · 输出到 {NewFogL}/{实例名}/mod.ini，每实例一份
 *   · 纯存表单，不参与任何读取/调用路径
 *
 * 不负责：
 *   · 分配短编号（由 ScanStage 负责）
 *   · 部署 mod（由 ModDeployer 负责）
 *   · 被任何阶段读取（本文件写出的 mod.ini 无人消费）
 *
 * 路径推导：
 *   · 源目录 modsDir = {NewFogL}/mods/{实例}/mods
 *   · 实例名 = modsDir.getParent().getFileName() = {实例}
 *   · NewFogL 根 = modsDir.getParent().getParent().getParent()
 *   · mod.ini = {NewFogL}/{实例}/mod.ini
 *
 * 表单格式（每行一表，空字段留空）：
 *   F-001 | foo.jar      | foo     | 1.2.3 | FORGE | enabled
 *   U-001 | bar.jar      | bar     |       | FORGE | disabled
 *
 * 被依赖：
 *   · DeployStage.deploy - 阶段 7 部署后调用
 */
public final class ModIniWriter {

    private static final String FILE_NAME = "mod.ini";
    private static final String DISABLED_SUFFIX = ".disabled";

    private ModIniWriter() {
    }

    /**
     * 写入 mod.ini
     *
     * 以源目录为准列出全部 jar（含禁用），并为其中已参与部署的项回填短编号。
     *
     * @param modsDir 源目录（mods/{实例}/mods）
     * @param mods    已解析并分配短编号的模组列表（仅启用）
     * @param logger  日志
     */
    public static void write(Path modsDir, List<ModDescriptor> mods, NewFogLogger logger) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            logger.warn(LogModule.Deploy, "mod.ini 写入跳过：源目录不存在 " + modsDir);
            return;
        }

        Path target = resolveTarget(modsDir);
        if (target == null) {
            logger.warn(LogModule.Deploy, "mod.ini 写入跳过：无法推导目标路径");
            return;
        }

        // 真实 jar 文件名 → 已部署描述符（含短编号）
        Map<String, ModDescriptor> byJarName = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getJarFileName() != null) {
                byJarName.put(mod.getJarFileName(), mod);
            }
        }

        try {
            List<String> lines = collectSourceEntries(modsDir, byJarName);
            Files.createDirectories(target.getParent());
            // M04-005：mod.ini 改原子写，避免半截表单
            com.newfogl.loader.util.AtomicFiles.writeString(target,
                    String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            logger.info(LogModule.Deploy,
                    "mod.ini 已写入: " + target + " (" + lines.size() + " 条)");
        } catch (IOException e) {
            logger.error(LogModule.Deploy, "mod.ini 写入失败: " + e.getMessage());
        }
    }

    /**
     * 推导目标路径 {NewFogL}/{实例名}/mod.ini
     */
    private static Path resolveTarget(Path modsDir) {
        Path instanceDir = modsDir.getParent();          // mods/{实例}
        Path modsParent = instanceDir != null ? instanceDir.getParent() : null; // mods
        Path root = modsParent != null ? modsParent.getParent() : null;         // NewFogL
        if (root == null || instanceDir == null) {
            return null;
        }
        return root.resolve(instanceDir.getFileName()).resolve(FILE_NAME);
    }

    /**
     * 枚举源目录条目，拼成表单行
     *
     * 覆盖两类：
     *   · *.jar             → 启用，回填短编号等元数据
     *   · *.jar.disabled    → 禁用，编号留空（未参与部署）
     * 其余文件（.toml/.json 等）忽略。
     */
    private static List<String> collectSourceEntries(Path modsDir,
                                                     Map<String, ModDescriptor> byJarName)
            throws IOException {
        List<SourceEntry> entries = new java.util.ArrayList<>();
        try (Stream<Path> stream = Files.list(modsDir)) {
            List<Path> files = stream.filter(Files::isRegularFile)
                    .collect(Collectors.toList());
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.endsWith(DISABLED_SUFFIX)) {
                    String jarName = name.substring(0,
                            name.length() - DISABLED_SUFFIX.length());
                    if (!jarName.endsWith(".jar")) {
                        continue;
                    }
                    entries.add(new SourceEntry(jarName, null, false));
                } else if (name.endsWith(".jar")) {
                    ModDescriptor mod = byJarName.get(name);
                    entries.add(new SourceEntry(name, mod, true));
                }
            }
        }

        // 启用项按短编号排序，禁用项按文件名排序，保证输出稳定
        entries.sort(Comparator.comparing(SourceEntry::sortKey));
        return entries.stream().map(SourceEntry::toLine).collect(Collectors.toList());
    }

    /** 源目录中的一个 mod 条目 */
    private static final class SourceEntry {
        private final String jarName;
        private final ModDescriptor mod;
        private final boolean enabled;

        SourceEntry(String jarName, ModDescriptor mod, boolean enabled) {
            this.jarName = jarName;
            this.mod = mod;
            this.enabled = enabled;
        }

        String sortKey() {
            String id = (mod != null && mod.getShortId() != null)
                    ? mod.getShortId() : "ZZZ-" + jarName;
            return enabled ? "0-" + id : "1-" + jarName;
        }

        String toLine() {
            String shortId = (mod != null && mod.getShortId() != null)
                    ? mod.getShortId() : "";
            String modId = (mod != null && mod.getModId() != null)
                    ? mod.getModId() : "";
            String version = (mod != null && mod.getVersion() != null)
                    ? mod.getVersion() : "";
            String loader = (mod != null && mod.getLoaderType() != null)
                    ? mod.getLoaderType().name() : "";
            String status = enabled ? "enabled" : "disabled";
            return shortId + " | " + jarName + " | " + modId + " | "
                    + version + " | " + loader + " | " + status;
        }
    }
}
