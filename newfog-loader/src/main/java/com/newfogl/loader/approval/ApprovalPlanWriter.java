package com.newfogl.loader.approval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * ApprovalPlanWriter - 审批单写入
 *
 * 文档依据：11 号文档 3.4 节（独立文件 newfog-approval.json）
 *
 * 职责：
 *   · 把 ApprovalPlan 写成 newfog-approval.json
 *   · 输出稳定的字段顺序，便于人工 diff
 *
 * 不负责：
 *   · 生成审批内容（由 ApprovalEngine 负责）
 *   · 读取（由 ApprovalPlanReader 负责）
 *
 * 被依赖：
 *   · PreTransformStage - 预转换完成后落盘
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalPlanWriter {

    /** 文件名，与文档 3.4 节一致 */
    public static final String FILE_NAME = "newfog-approval.json";

    private ApprovalPlanWriter() {
    }

    /**
     * 写入审批单
     *
     * @param cacheDir 实例缓存目录
     * @param plan     审批单
     * @return 文件路径
     * @throws IOException 写入失败
     */
    public static Path write(Path cacheDir, ApprovalPlan plan) throws IOException {
        Files.createDirectories(cacheDir);
        Path file = cacheDir.resolve(FILE_NAME);
        Files.writeString(file, toJson(plan), StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 转 JSON 文本
     *
     * @param plan 审批单
     * @return JSON
     */
    private static String toJson(ApprovalPlan plan) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"gameVersion\": \"").append(esc(plan.gameVersion)).append("\",\n");
        sb.append("  \"fingerprint\": \"").append(esc(plan.fingerprint)).append("\",\n");
        sb.append("  \"classes\": {\n");

        int i = 0;
        int total = plan.entries().size();
        for (Map.Entry<String, ClassApproval> entry : plan.entries().entrySet()) {
            ClassApproval approval = entry.getValue();
            sb.append("    \"").append(esc(entry.getKey())).append("\": {\n");
            sb.append("      \"baseline\": \"").append(esc(approval.baselineSha1))
                    .append("\",\n");
            sb.append("      \"steps\": [");

            for (int s = 0; s < approval.steps.size(); s++) {
                TransformStep step = approval.steps.get(s);
                if (s > 0) {
                    sb.append(", ");
                }
                sb.append("{\"step\": ").append(step.step)
                        .append(", \"requestId\": \"").append(esc(step.requestId))
                        .append("\", \"modId\": \"").append(esc(step.modId))
                        .append("\", \"loader\": \"").append(esc(step.loader))
                        .append("\", \"kind\": \"").append(step.kind.name())
                        .append("\", \"target\": \"").append(esc(step.target))
                        .append("\", \"priority\": ").append(step.priority)
                        .append(", \"verdict\": \"").append(step.verdict.name())
                        .append("\", \"reason\": \"").append(esc(step.reason))
                        .append("\", \"hashAfter\": \"").append(esc(step.hashAfter))
                        .append("\"}");
            }

            sb.append("]\n");
            sb.append("    }");
            if (++i < total) {
                sb.append(",");
            }
            sb.append("\n");
        }

        sb.append("  },\n");

        // 按模组汇总：即使全部被拒也要出现在这里，避免"没写进 classes 就等于没发生"
        sb.append("  \"mods\": [");
        for (int m = 0; m < plan.mods().size(); m++) {
            ModApproval mod = plan.mods().get(m);
            if (m > 0) {
                sb.append(", ");
            }
            sb.append("{\"modId\": \"").append(esc(mod.modId))
                    .append("\", \"loader\": \"").append(esc(mod.loader))
                    .append("\", \"jarHash\": \"").append(esc(mod.jarHash))
                    .append("\", \"total\": ").append(mod.total)
                    .append(", \"approved\": ").append(mod.approved)
                    .append(", \"rejected\": ").append(mod.rejected)
                    .append(", \"state\": \"").append(esc(mod.state))
                    .append("\"}");
        }
        sb.append("],\n");

        // 目标不在基线的请求（混入别的模组），单独列出便于核对
        sb.append("  \"externalTargets\": [");
        for (int e = 0; e < plan.externalTargets().size(); e++) {
            if (e > 0) {
                sb.append(", ");
            }
            sb.append('"').append(esc(plan.externalTargets().get(e))).append('"');
        }
        sb.append("]\n");

        sb.append("}\n");
        return sb.toString();
    }

    /**
     * JSON 字符串转义
     *
     * @param s 原始文本
     * @return 可放进 JSON 字符串的文本
     */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
