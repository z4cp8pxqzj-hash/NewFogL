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
        // M06-002：planVersion + loaderVersions 随单写盘，运行期重算指纹用
        sb.append("  \"planVersion\": ").append(plan.planVersion).append(",\n");
        sb.append("  \"gameVersion\": \"").append(esc(plan.gameVersion)).append("\",\n");
        sb.append("  \"loaderVersions\": [");
        for (int l = 0; l < plan.loaderVersions.size(); l++) {
            if (l > 0) {
                sb.append(", ");
            }
            sb.append('"').append(esc(plan.loaderVersions.get(l))).append('"');
        }
        sb.append("],\n");
        sb.append("  \"fingerprint\": \"").append(esc(plan.fingerprint)).append("\",\n");
        sb.append("  \"classes\": {\n");

        int i = 0;
        int total = plan.entries().size();
        for (Map.Entry<String, ClassApproval> entry : plan.entries().entrySet()) {
            ClassApproval approval = entry.getValue();
            sb.append("    \"").append(esc(entry.getKey())).append("\": {\n");
            sb.append("      \"baseline\": \"").append(esc(approval.baselineSha1))
                    .append("\",\n");
            // M06-003（11 号文档 3.4 节）：finalHash 是全部通过步骤执行完的预期结果，
            // 与步骤同源（由 ClassApproval 推导），写出来便于人工核对与后续试用校验
            sb.append("      \"finalHash\": \"").append(esc(approval.finalHash))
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
                    .append("\", \"version\": \"").append(esc(mod.version))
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
     * M06-008 修复：补齐控制字符转义（\n \r \t \b \f 及其余
     * U+0000–U+001F 的 \\u00XX 形式）。旧实现只转义反斜杠与双引号，
     * 异常 modId / 类名 / 裁决原因带裸控制字符时会写出非法 JSON，
     * 审批单读回解析失败。
     *
     * @param s 原始文本
     * @return 可放进 JSON 字符串的文本
     */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        // 其余 C0 控制字符统一转义为反斜杠 u 加 4 位十六进制，
                        // 保证写出的一定是合法 JSON
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
