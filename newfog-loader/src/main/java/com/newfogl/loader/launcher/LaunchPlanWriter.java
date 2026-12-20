package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.resolver.CycleGroupResolver;
import com.newfogl.loader.sandbox.SandboxPlanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * LaunchPlanWriter - 启动计划写入器
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.0 节
 *          02 号文档（接口文档）5.2 节
 *
 * 职责：
 *   · 把沙盒规划、加载顺序、Java 路径、脚本路径写成 newfog-rules.json
 *   · 输出到 {cacheDir}/newfog-rules.json
 *   · 供启动器侧读取
 *
 * 不负责：
 *   · 生成沙盒（由 SandboxPlanner 负责）
 *   · 生成加载顺序（由 TopologicalSorter 负责）
 *   · 生成脚本（由 ScriptGenerator 负责）
 *
 * 被依赖：
 *   · Main - 阶段9 生成启动脚本前调用
 */
public class LaunchPlanWriter {

    private static final String RULES_FILE = "newfog-rules.json";

    /**
     * 写入启动计划
     *
     * @param cacheDir     缓存目录
     * @param instanceName 实例名
     * @param gameVersion  游戏版本（固定 1.20.1）
     * @param javaVersion  Java 版本（17 或 21）
     * @param javaPath     Java 可执行文件路径
     * @param scriptPath   启动脚本路径
     * @param sandboxes    沙盒规划结果
     * @param loadOrder    拓扑排序结果（短编号列表）
     * @param cycleGroups  环组列表
     * @param mods         所有模组（用于生成 shortIdMap）
     * @param logger       日志
     */
    public static void write(Path cacheDir,
                             String instanceName,
                             String gameVersion,
                             int javaVersion,
                             String javaPath,
                             String scriptPath,
                             List<SandboxPlanner.SandboxPlan> sandboxes,
                             List<String> loadOrder,
                             List<CycleGroupResolver.CycleGroup> cycleGroups,
                             List<ModDescriptor> mods,
                             NewFogLogger logger) {

        if (cacheDir == null) {
            return;
        }

        try {
            if (!Files.exists(cacheDir)) {
                Files.createDirectories(cacheDir);
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");

            // 基础信息
            sb.append("  \"instanceName\": \"").append(esc(instanceName)).append("\",\n");
            sb.append("  \"gameVersion\": \"").append(esc(gameVersion)).append("\",\n");
            sb.append("  \"loader\": \"mixed\",\n");
            sb.append("  \"loaderVersion\": \"mixed\",\n");
            sb.append("  \"javaVersion\": ").append(javaVersion).append(",\n");
            sb.append("  \"javaPath\": \"").append(esc(javaPath)).append("\",\n");
            sb.append("  \"scriptPath\": \"").append(esc(scriptPath)).append("\",\n");

            // sandboxes
            sb.append("  \"sandboxes\": [\n");
            if (sandboxes != null) {
                for (int i = 0; i < sandboxes.size(); i++) {
                    SandboxPlanner.SandboxPlan plan = sandboxes.get(i);
                    sb.append("    {\n");
                    sb.append("      \"loader\": \"").append(esc(plan.getLoader().name())).append("\",\n");
                    sb.append("      \"classLoaderName\": \"").append(esc(plan.getClassLoaderName())).append("\",\n");
                    sb.append("      \"sharedLibs\": ").append(strArray(plan.getSharedLibs())).append(",\n");
                    sb.append("      \"privateLibs\": ").append(strArray(plan.getPrivateLibs())).append(",\n");
                    sb.append("      \"mods\": ").append(strArray(plan.getMods())).append("\n");
                    sb.append("    }");
                    if (i < sandboxes.size() - 1) sb.append(",");
                    sb.append("\n");
                }
            }
            sb.append("  ],\n");

            // loadOrder
            sb.append("  \"loadOrder\": ").append(strArray(loadOrder)).append(",\n");

            // cycleGroups
            sb.append("  \"cycleGroups\": [\n");
            if (cycleGroups != null) {
                for (int i = 0; i < cycleGroups.size(); i++) {
                    CycleGroupResolver.CycleGroup group = cycleGroups.get(i);
                    sb.append("    {\n");
                    sb.append("      \"groupId\": \"").append(esc(group.getGroupId())).append("\",\n");
                    sb.append("      \"nodes\": ").append(strArray(group.getNodes())).append("\n");
                    sb.append("    }");
                    if (i < cycleGroups.size() - 1) sb.append(",");
                    sb.append("\n");
                }
            }
            sb.append("  ],\n");

            // shortIdMap：先收集条目，再拼接，避免尾逗号
            sb.append("  \"shortIdMap\": {");
            if (mods != null) {
                List<String> entries = new ArrayList<>();
                for (ModDescriptor mod : mods) {
                    if (mod.getModId() == null || mod.getShortId() == null) {
                        continue;
                    }
                    String longId = mod.getLoaderType().name().toLowerCase()
                            + ":" + mod.getModId();
                    entries.add("    \"" + esc(longId) + "\": \""
                            + esc(mod.getShortId()) + "\"");
                }
                if (!entries.isEmpty()) {
                    sb.append("\n");
                    sb.append(String.join(",\n", entries));
                    sb.append("\n");
                }
            }
            sb.append("  }\n");

            sb.append("}\n");

            Path rulesPath = cacheDir.resolve(RULES_FILE);
            // M04-004 修复：newfog-rules.json 是 C++ 侧 RulesParser 在
            // PLAN_READY 后读取的启动计划，直写截断会拿到半份计划——
            // 对齐 SandboxPlanWriter 的"临时文件 + 原子替换"模式
            com.newfogl.loader.util.AtomicFiles.writeString(rulesPath, sb.toString(),
                    StandardCharsets.UTF_8);

            logger.info(LogModule.Launcher,
                    "启动计划已写入: " + rulesPath.getFileName());

        } catch (IOException e) {
            logger.error(LogModule.Launcher, "启动计划写入失败: " + e.getMessage());
        }
    }

    /**
     * 字符串数组转 JSON 数组
     */
    private static String strArray(List<String> list) {
        if (list == null || list.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append("\"").append(esc(list.get(i))).append("\"");
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * JSON 字符串转义
     */
    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                // M04-016 修复：其余 C0 控制字符统一转义为反斜杠 u 加 4 位十六进制
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}