package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.resolver.CycleGroupResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LoadOrderReportWriter - 静态分析报告
 *
 * 文档依据：03 号文档 8.1 ~ 8.5 节（依赖解析与加载顺序）、11 号文档 3.1 节（房间划分）
 *
 * 职责：
 *   · 把扫描、分类、依赖解析的结果写成 newfog-analysis.json
 *   · 记录每家加载器各有几个模组（分类统计）
 *   · 记录依赖拓扑算出来的加载顺序：第几个是谁、属于哪个房间、硬依赖是什么
 *   · 记录环组（互相依赖、无法拓扑排序的那一组）
 *   · 在日志里打一行摘要，方便直接看
 *
 * 不负责：
 *   · 排序算法本身（由 TopologicalSorter / CycleGroupResolver 负责）
 *   · 分类判断本身（由 LoaderDetector 负责）
 *   · 运行时真实顺序（那是动态分析，由游戏进程侧记录）
 *
 * 被依赖：
 *   · LoaderPipeline - 依赖解析之后调用一次
 *
 * 与动态报告的分工：
 *   · 本文件是"打算怎么加载"：静态元数据 + 依赖拓扑，进游戏前就有
 *   · newfog-loadorder.json 是"实际怎么加载"：进游戏后每个模组初始化的真实顺序与结果
 */
public final class LoadOrderReportWriter {

    /** 报告文件名 */
    public static final String FILE_NAME = "newfog-analysis.json";

    /** 目标游戏版本，写在报告里便于日后多版本扩展 */
    private static final String GAME_VERSION = "1.20.1";

    /** 日志摘要里最多列多少个顺序 */
    private static final int SUMMARY_LIMIT = 12;

    private LoadOrderReportWriter() {
    }

    /**
     * 写静态分析报告
     *
     * @param context     加载器上下文
     * @param mods        扫描出的模组
     * @param loadOrder   依赖拓扑给出的短编号顺序
     * @param cycleGroups 环组
     * @return 报告路径；写入失败返回 null
     */
    public static Path write(LoaderContext context,
                             List<ModDescriptor> mods,
                             List<String> loadOrder,
                             List<CycleGroupResolver.CycleGroup> cycleGroups) {
        Path cacheDir = context.paths.cacheDir;
        if (cacheDir == null) {
            return null;
        }

        try {
            Files.createDirectories(cacheDir);

            Map<String, ModDescriptor> byShortId = new LinkedHashMap<>();
            for (ModDescriptor mod : mods) {
                if (mod.getShortId() != null) {
                    byShortId.put(mod.getShortId(), mod);
                }
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"gameVersion\": \"") .append(esc(GAME_VERSION)).append("\",\n");

            // ---- 分类统计 ----
            Map<LoaderTag, Integer> counts = new LinkedHashMap<>();
            for (LoaderTag tag : LoaderTag.values()) {
                counts.put(tag, 0);
            }
            for (ModDescriptor mod : mods) {
                counts.merge(mod.getLoaderType(), 1, Integer::sum);
            }

            sb.append("  \"classification\": {");
            boolean firstCount = true;
            for (Map.Entry<LoaderTag, Integer> entry : counts.entrySet()) {
                if (!firstCount) {
                    sb.append(", ");
                }
                firstCount = false;
                sb.append("\"").append(entry.getKey().name().toLowerCase()).append("\": ")
                        .append(entry.getValue());
            }
            sb.append("},\n");

            // ---- 加载顺序 ----
            sb.append("  \"loadOrder\": [\n");
            List<String> order = loadOrder == null ? List.of() : loadOrder;
            for (int i = 0; i < order.size(); i++) {
                String shortId = order.get(i);
                ModDescriptor mod = byShortId.get(shortId);
                sb.append("    {\n");
                sb.append("      \"index\": ").append(i + 1).append(",\n");
                sb.append("      \"shortId\": \"").append(esc(shortId)).append("\",\n");
                if (mod == null) {
                    sb.append("      \"modId\": \"\",\n");
                    sb.append("      \"version\": \"\",\n");
                    sb.append("      \"loader\": \"\",\n");
                    sb.append("      \"jar\": \"\",\n");
                    // M04-011 修复：与正常分支字段类型对齐——hardDeps 统一为
                    // 字符串（逗号分隔），缺失分支原为 [] 数组，JSON 消费端
                    // 无法按同一类型解析
                    sb.append("      \"hardDeps\": \"\"\n");
                } else {
                    sb.append("      \"modId\": \"").append(esc(mod.getModId())).append("\",\n");
                    sb.append("      \"version\": \"").append(esc(mod.getVersion())).append("\",\n");
                    sb.append("      \"loader\": \"").append(esc(mod.getLoaderType().name())).append("\",\n");
                    sb.append("      \"jar\": \"").append(esc(mod.getJarFileName())).append("\",\n");
                    sb.append("      \"hardDeps\": \"").append(hardDeps(mod)).append("\"\n");
                }
                sb.append("    }");
                if (i < order.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }
            sb.append("  ],\n");

            // ---- 环组 ----
            sb.append("  \"cycleGroups\": [\n");
            List<CycleGroupResolver.CycleGroup> groups =
                    cycleGroups == null ? List.of() : cycleGroups;
            for (int i = 0; i < groups.size(); i++) {
                CycleGroupResolver.CycleGroup group = groups.get(i);
                sb.append("    {\"groupId\": \"").append(esc(group.getGroupId()))
                        .append("\", \"nodes\": ");
                appendStringArray(sb, group.getNodes());
                sb.append("}");
                if (i < groups.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }
            sb.append("  ]\n");
            sb.append("}\n");

            Path file = cacheDir.resolve(FILE_NAME);
            // M04-005：分析报告改原子写，避免半份 JSON
            com.newfogl.loader.util.AtomicFiles.writeString(file, sb.toString(),
                    StandardCharsets.UTF_8);

            logSummary(context, counts, order, byShortId);
            context.logger.info(LogModule.Launcher,
                    "静态分析报告已写入: " + file.getFileName());
            return file;

        } catch (IOException | RuntimeException e) {
            context.logger.warn(LogModule.Launcher, "静态分析报告写入失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 打一行人人都能看懂的摘要
     *
     * @param context   上下文
     * @param counts    分类统计
     * @param order     加载顺序
     * @param byShortId 短编号索引
     */
    private static void logSummary(LoaderContext context,
                                   Map<LoaderTag, Integer> counts,
                                   List<String> order,
                                   Map<String, ModDescriptor> byShortId) {
        StringBuilder rooms = new StringBuilder();
        for (LoaderTag tag : new LoaderTag[]{LoaderTag.FORGE, LoaderTag.NEOFORGE,
                LoaderTag.FABRIC, LoaderTag.UNKNOWN}) {
            int count = counts.getOrDefault(tag, 0);
            if (count == 0) {
                continue;
            }
            if (rooms.length() > 0) {
                rooms.append(" / ");
            }
            rooms.append(label(tag)).append(' ').append(count);
        }
        context.logger.info(LogModule.Arbiter,
                "静态分析·分类: " + (rooms.length() == 0 ? "没有模组" : rooms.toString()));

        StringBuilder chain = new StringBuilder();
        int shown = 0;
        for (String shortId : order) {
            if (shown >= SUMMARY_LIMIT) {
                chain.append(" → …");
                break;
            }
            ModDescriptor mod = byShortId.get(shortId);
            if (chain.length() > 0) {
                chain.append(" → ");
            }
            chain.append(mod == null || mod.getModId() == null ? shortId : mod.getModId());
            shown++;
        }
        context.logger.info(LogModule.Arbiter,
                "静态分析·顺序(" + order.size() + "): "
                        + (chain.length() == 0 ? "无" : chain.toString()));
    }

    /**
     * 拼一个模组的硬依赖，形如 a>=1.0, b
     *
     * @param mod 模组
     * @return 依赖说明
     */
    private static String hardDeps(ModDescriptor mod) {
        List<String> parts = new ArrayList<>();
        for (Dependency dep : mod.getHardDeps()) {
            if (dep.getModId() == null || dep.getModId().isEmpty()) {
                continue;
            }
            String range = dep.getVersionRange();
            parts.add(range == null || range.isEmpty()
                    ? dep.getModId() : dep.getModId() + " " + range);
        }
        return String.join(", ", parts);
    }

    /**
     * 加载器标签的中文名
     *
     * @param tag 标签
     * @return 显示名
     */
    private static String label(LoaderTag tag) {
        switch (tag) {
            case FORGE:
                return "Forge";
            case NEOFORGE:
                return "NeoForge";
            case FABRIC:
                return "Fabric";
            default:
                return "未识别";
        }
    }

    private static void appendStringArray(StringBuilder sb, List<String> values) {
        sb.append("[");
        if (values != null) {
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append("\"").append(esc(values.get(i))).append("\"");
            }
        }
        sb.append("]");
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:   sb.append(c);
            }
        }
        return sb.toString();
    }
}
